package com.rapidohelper.autoaccept

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * High-speed AccessibilityService (v3) with cross-app floating overlay detection.
 *
 * Privacy guarantee:
 * - XML omits packageNames ONLY so Android does not drop cross-app TYPE_WINDOWS_CHANGED events
 *   when Rapido pops an order card over Google Maps, WhatsApp, Home, or another app.
 * - Kotlin strictly inspects ONLY windows where root.packageName == "com.rapido.rider".
 * - Text from every other app (WhatsApp, PhonePe, UPI, OTPs, Settings, etc.) is NEVER read.
 *
 * Speed & click reliability:
 * - 0 ms instant reaction on com.rapido.rider events and window changes.
 * - Lightweight 250 ms overlay window check while other apps are active (near-zero battery).
 * - Fires ACTION_CLICK first (~1-3 ms). If the same card is still visible 180 ms later
 *   (common React Native quirk), automatically follows up with a 45 ms dispatchGesture tap.
 * - All logging and TTS voice alerts run asynchronously AFTER clicking.
 */
class RapidoAccessibilityService : AccessibilityService(), TextToSpeech.OnInitListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private val diagTimeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Volatile
    private var ttsReady = false
    private var tts: TextToSpeech? = null
    private var currentTtsLang: String = ""

    private var lastClickElapsedMs = 0L
    private var lastAcceptedSignature = ""
    private var lastAcceptedElapsedMs = 0L
    private var lastLoggedSkipSignature = ""
    private var lastLoggedSkipElapsedMs = 0L
    private var lastDiagElapsedMs = 0L
    private var lastRawMissElapsedMs = 0L
    private var lastCrossAppScanElapsedMs = 0L

    private var pendingRunnable: Runnable? = null
    private var pendingSignature: String = ""
    private var gestureVerifyRunnable: Runnable? = null

    companion object {
        const val RAPIDO_PACKAGE = "com.rapido.rider"
        private const val CLICK_COOLDOWN_MS = 650L
        private const val SAME_CARD_ACCEPT_WINDOW_MS = 4500L
        private const val SAME_CARD_SKIP_LOG_WINDOW_MS = 3500L
        private const val CROSS_APP_SCAN_INTERVAL_MS = 200L
        private const val GESTURE_VERIFY_DELAY_MS = 180L
        private const val DIAG_THROTTLE_MS = 2000L
        private const val RAW_MISS_THROTTLE_MS = 3500L
        private const val MAX_CARD_NODES = 120
        private const val MAX_DFS_NODES = 900

        private val QUICK_FARE_HINT = Regex("""(?:₹|Rs\.?|INR)\s*\d""", RegexOption.IGNORE_CASE)
        private val QUICK_DIST_HINT = Regex("""\d+(?:\.\d+)?\s*(?:kms?|m)\b""", RegexOption.IGNORE_CASE)
        private val ACCEPT_LABEL_REGEX = Regex(
            """^(?:tap\s+to\s+)?accept(?:\s+(?:ride|order|now)|\s*\(\d+\)|\s+\d+s?)?$""",
            RegexOption.IGNORE_CASE
        )

        @Volatile
        var isServiceConnected: Boolean = false
            private set

        @Volatile
        var instance: RapidoAccessibilityService? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        isServiceConnected = true
        FilterStore.watch(applicationContext)
        initTts()
        saveDiagAsync("v3 connected · watching Rapido overlays across all apps")
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            applyTtsLanguage(FilterStore.get(applicationContext).voiceLanguage)
        }
    }

    private fun initTts() {
        try {
            tts = TextToSpeech(applicationContext, this)
        } catch (_: Exception) {
            ttsReady = false
        }
    }

    private fun applyTtsLanguage(lang: String) {
        if (!ttsReady || currentTtsLang == lang) return
        val locale = if (lang == "hi") {
            Locale.forLanguageTag("hi-IN")
        } else {
            Locale.forLanguageTag("en-IN")
        }
        try {
            val res = tts?.setLanguage(locale)
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.setLanguage(Locale.ENGLISH)
            }
            tts?.setSpeechRate(1.1f)
            currentTtsLang = lang
        } catch (_: Exception) {
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val startNs = SystemClock.elapsedRealtimeNanos()
        if (event == null) return

        val config = FilterStore.get(applicationContext)
        if (!config.enabled) {
            cancelPendingAccept()
            return
        }

        val eventType = event.eventType
        val eventPkg = event.packageName?.toString()
        val isRapidoEvent = eventPkg == RAPIDO_PACKAGE

        // Handle Rapido notification alert (diagnostic only — never clicks arbitrary notifications)
        if (eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            if (isRapidoEvent) {
                saveDiagAsync("Rapido notification arrived · scanning overlay windows")
                // Fall through immediately to check if a floating order window opened
            } else {
                return
            }
        }

        // Ignore high-frequency typing/scrolling inside non-Rapido apps (zero privacy leak, low battery),
        // but still check for a floating Rapido overlay on window changes or every 250 ms.
        if (!isRapidoEvent && eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs - lastCrossAppScanElapsedMs < CROSS_APP_SCAN_INTERVAL_MS) return
            lastCrossAppScanElapsedMs = nowMs
        }

        // Strictly collect ONLY windows owned by com.rapido.rider (never reads any other app's content!)
        val candidateRoots = collectRapidoWindowRoots(if (isRapidoEvent) event else null)
        if (candidateRoots.isEmpty()) {
            // Only update diagnostic for actual Rapido events so non-Rapido browsing stays silent.
            if (isRapidoEvent) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastDiagElapsedMs > DIAG_THROTTLE_MS) {
                    lastDiagElapsedMs = now
                    saveDiagAsync("Rapido event seen · 0 readable windows")
                }
            }
            return
        }

        try {
            var matchedAccept: AccessibilityNodeInfo? = null
            var matchedRoot: AccessibilityNodeInfo? = null

            for (root in candidateRoots) {
                val found = findVisibleAcceptNode(root)
                if (found != null) {
                    matchedAccept = found
                    matchedRoot = root
                    break
                }
            }

            if (matchedAccept == null || matchedRoot == null) {
                if (pendingRunnable != null) cancelPendingAccept()
                val now = SystemClock.elapsedRealtime()
                if (isRapidoEvent && (now - lastDiagElapsedMs) > DIAG_THROTTLE_MS) {
                    lastDiagElapsedMs = now
                    val sampleRoot = candidateRoots.first()
                    val previewLines = ArrayList<String>(40)
                    collectVisibleTexts(sampleRoot, previewLines, 0)
                    saveDiagAsync("Rapido active (${candidateRoots.size} win, ${previewLines.size} texts) · no Accept yet")
                    if (config.debugLogNodes && previewLines.isNotEmpty() && (now - lastRawMissElapsedMs) > RAW_MISS_THROTTLE_MS) {
                        lastRawMissElapsedMs = now
                        saveRawAsync(previewLines)
                    }
                }
                return
            }

            val cardRoot = findEnclosingCardContainer(matchedAccept, matchedRoot)
            val cardLines = ArrayList<String>(28)
            collectVisibleTexts(cardRoot, cardLines, 0)

            val ride = RapidoParser.parse(cardLines)
            val sig = ride.signature()
            val now = SystemClock.elapsedRealtime()

            // Prevent double-clicking or spamming logs for the same ticking card
            if (sig == lastAcceptedSignature && (now - lastAcceptedElapsedMs) < SAME_CARD_ACCEPT_WINDOW_MS) {
                return
            }
            if ((now - lastClickElapsedMs) < CLICK_COOLDOWN_MS) {
                return
            }

            val decision = FilterEngine.evaluate(ride, config)
            val elapsedMs = ((SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000L).coerceAtLeast(1L)

            if (!decision.shouldAccept) {
                if (sig != lastLoggedSkipSignature || (now - lastLoggedSkipElapsedMs) > SAME_CARD_SKIP_LOG_WINDOW_MS) {
                    lastLoggedSkipSignature = sig
                    lastLoggedSkipElapsedMs = now
                    val rawSnapshot = if (config.debugLogNodes) ArrayList(cardLines) else emptyList()
                    logAsync(ride, config, "SKIPPED", decision.reason, elapsedMs, rawSnapshot)
                    saveDiagAsync("Accept FOUND · SKIPPED (${decision.reason})")
                }
                return
            }

            // Dry-run mode: verifies parsing & filters without tapping Accept
            if (config.dryRunMode) {
                lastAcceptedSignature = sig
                lastAcceptedElapsedMs = now
                val rawSnapshot = if (config.debugLogNodes) ArrayList(cardLines) else emptyList()
                logAsync(ride, config, "TEST_MATCH", decision.reason, elapsedMs, rawSnapshot)
                saveDiagAsync("TEST MATCH · ${ride.summaryFare()} (${elapsedMs}ms)")
                speakAfterAction(ride, config, isDryRun = true)
                return
            }

            // Match! Execute instantly if delay == 0, otherwise schedule safely.
            if (config.acceptDelayMs <= 0L) {
                cancelPendingAccept()
                executeAccept(matchedAccept, ride, config, sig, decision.reason, elapsedMs, cardLines)
            } else if (pendingSignature != sig) {
                cancelPendingAccept()
                pendingSignature = sig
                val rawSnapshot = if (config.debugLogNodes) ArrayList(cardLines) else emptyList()
                val delayed = Runnable {
                    pendingRunnable = null
                    pendingSignature = ""
                    val freshCfg = FilterStore.get(applicationContext)
                    if (!freshCfg.enabled || freshCfg.dryRunMode) return@Runnable

                    val freshRoots = collectRapidoWindowRoots(null)
                    var freshAccept: AccessibilityNodeInfo? = null
                    var freshRoot: AccessibilityNodeInfo? = null
                    for (r in freshRoots) {
                        val f = findVisibleAcceptNode(r)
                        if (f != null) {
                            freshAccept = f
                            freshRoot = r
                            break
                        }
                    }
                    if (freshAccept == null || freshRoot == null) return@Runnable

                    val freshCard = findEnclosingCardContainer(freshAccept, freshRoot)
                    val freshLines = ArrayList<String>(28)
                    collectVisibleTexts(freshCard, freshLines, 0)
                    val freshRide = RapidoParser.parse(freshLines)
                    if (freshRide.signature() != sig) return@Runnable

                    val totalMs = ((SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000L).coerceAtLeast(1L)
                    executeAccept(freshAccept, freshRide, freshCfg, sig, decision.reason, totalMs, rawSnapshot)
                }
                pendingRunnable = delayed
                mainHandler.postDelayed(delayed, config.acceptDelayMs)
            }
        } catch (_: Exception) {
            // Transient UI races during animations are normal; ignore safely.
        }
    }

    /**
     * Collects every visible window owned strictly by com.rapido.rider.
     * Never returns or inspects any window from WhatsApp, UPI, Banking, SMS, or Settings.
     */
    private fun collectRapidoWindowRoots(rapidoEvent: AccessibilityEvent?): List<AccessibilityNodeInfo> {
        val roots = ArrayList<AccessibilityNodeInfo>(4)

        // 1. All interactive windows (catches floating order overlay on top of ANY other app)
        try {
            val allWindows = windows
            if (allWindows != null) {
                for (win in allWindows) {
                    val r = try { win.root } catch (_: Exception) { null } ?: continue
                    val pkg = try { r.packageName?.toString() } catch (_: Exception) { null }
                    if (pkg == RAPIDO_PACKAGE) {
                        roots.add(r)
                    }
                }
            }
        } catch (_: Exception) {
        }

        // 2. Fallback: active window (only if it belongs to com.rapido.rider)
        try {
            val active = rootInActiveWindow
            if (active != null && active.packageName?.toString() == RAPIDO_PACKAGE) {
                if (roots.none { it == active }) {
                    roots.add(active)
                }
            }
        } catch (_: Exception) {
        }

        // 3. Fallback: Rapido event's own window root
        if (roots.isEmpty() && rapidoEvent != null) {
            try {
                var src = rapidoEvent.source
                if (src != null) {
                    for (i in 0 until 20) {
                        val p = src?.parent ?: break
                        src = p
                    }
                    if (src != null && src.packageName?.toString() == RAPIDO_PACKAGE) {
                        roots.add(src)
                    }
                }
            } catch (_: Exception) {
            }
        }

        return roots
    }

    private fun executeAccept(
        acceptNode: AccessibilityNodeInfo,
        ride: ParsedRide,
        config: FilterConfig,
        sig: String,
        reason: String,
        reactionMs: Long,
        cardLines: List<String>
    ) {
        val now = SystemClock.elapsedRealtime()
        lastClickElapsedMs = now
        val savedRect = Rect()
        try {
            acceptNode.getBoundsInScreen(savedRect)
        } catch (_: Exception) {
        }

        val clicked = tryPerformClick(acceptNode)
        if (clicked) {
            lastAcceptedSignature = sig
            lastAcceptedElapsedMs = now
            val rawSnapshot = if (config.debugLogNodes) ArrayList(cardLines) else emptyList()
            logAsync(ride, config, "ACCEPTED", reason, reactionMs, rawSnapshot)
            saveDiagAsync("ACCEPTED ${ride.summaryFare()} in ${reactionMs}ms (ACTION_CLICK)")
            speakAfterAction(ride, config, isDryRun = false)
            scheduleGestureBackupIfStillShowing(sig, savedRect)
        } else {
            val fallbackDispatched = tryGestureTapBounds(savedRect) || tryGestureTap(acceptNode)
            val status = if (fallbackDispatched) "ACCEPTED" else "CLICK_FAILED"
            if (fallbackDispatched) {
                lastAcceptedSignature = sig
                lastAcceptedElapsedMs = now
                saveDiagAsync("ACCEPTED ${ride.summaryFare()} in ${reactionMs}ms (gesture)")
                speakAfterAction(ride, config, isDryRun = false)
            } else {
                saveDiagAsync("CLICK FAILED on Accept button")
            }
            val rawSnapshot = if (config.debugLogNodes) ArrayList(cardLines) else emptyList()
            val note = if (fallbackDispatched) "$reason (gesture)" else "Could not tap Accept button"
            logAsync(ride, config, status, note, reactionMs, rawSnapshot)
        }
    }

    /**
     * Some React Native buttons report ACTION_CLICK = true but only trigger on a real touch event.
     * If the exact same order card is still sitting on screen 180 ms later, fire one gesture tap.
     */
    private fun scheduleGestureBackupIfStillShowing(sig: String, rect: Rect) {
        cancelGestureVerify()
        if (rect.width() <= 0 || rect.height() <= 0) return
        val check = Runnable {
            gestureVerifyRunnable = null
            val cfg = FilterStore.get(applicationContext)
            if (!cfg.enabled || cfg.dryRunMode) return@Runnable
            val freshRoots = collectRapidoWindowRoots(null)
            for (r in freshRoots) {
                val stillAccept = findVisibleAcceptNode(r) ?: continue
                val card = findEnclosingCardContainer(stillAccept, r)
                val lines = ArrayList<String>(24)
                collectVisibleTexts(card, lines, 0)
                if (RapidoParser.parse(lines).signature() == sig) {
                    val freshRect = Rect()
                    try {
                        stillAccept.getBoundsInScreen(freshRect)
                    } catch (_: Exception) {
                    }
                    val target = if (freshRect.width() > 0 && freshRect.height() > 0) freshRect else rect
                    if (tryGestureTapBounds(target)) {
                        saveDiagAsync("Backup gesture tap fired on Accept")
                    }
                    return@Runnable
                }
            }
        }
        gestureVerifyRunnable = check
        mainHandler.postDelayed(check, GESTURE_VERIFY_DELAY_MS)
    }

    private fun cancelGestureVerify() {
        val r = gestureVerifyRunnable
        if (r != null) {
            mainHandler.removeCallbacks(r)
            gestureVerifyRunnable = null
        }
    }

    private fun findVisibleAcceptNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val bounds = Rect()
        var fallbackHiddenMatch: AccessibilityNodeInfo? = null

        // Fast path: Android built-in text index lookup (< 1 ms)
        val matches = try {
            root.findAccessibilityNodeInfosByText("Accept")
        } catch (_: Exception) {
            null
        }
        if (matches != null) {
            for (node in matches) {
                if (!isAcceptButtonNode(node, bounds)) continue
                val visible = try { node.isVisibleToUser } catch (_: Exception) { true }
                if (visible) return node
                if (fallbackHiddenMatch == null) fallbackHiddenMatch = node
            }
        }

        // Reliable fallback: DFS checks contentDescription too (handles custom RN/Compose widgets)
        val counter = intArrayOf(0)
        val dfsHit = findAcceptDfs(root, bounds, 0, counter)
        return dfsHit ?: fallbackHiddenMatch
    }

    private fun findAcceptDfs(
        node: AccessibilityNodeInfo?,
        bounds: Rect,
        depth: Int,
        visited: IntArray
    ): AccessibilityNodeInfo? {
        if (node == null || depth > 26 || visited[0] >= MAX_DFS_NODES) return null
        visited[0]++
        try {
            if (isAcceptButtonNode(node, bounds)) {
                val visible = try { node.isVisibleToUser } catch (_: Exception) { true }
                if (visible) return node
            }
            val count = node.childCount
            for (i in 0 until count) {
                if (visited[0] >= MAX_DFS_NODES) break
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                val hit = findAcceptDfs(child, bounds, depth + 1, visited)
                if (hit != null) return hit
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun isAcceptButtonNode(node: AccessibilityNodeInfo, bounds: Rect): Boolean {
        return try {
            val label = (node.text?.toString()?.ifBlank { null }
                ?: node.contentDescription?.toString()
                ?: "").replace('\n', ' ').trim()
            if (label.isEmpty() || label.length > 22) return false
            if (!ACCEPT_LABEL_REGEX.matches(label)) return false

            node.getBoundsInScreen(bounds)
            bounds.width() > 0 && bounds.height() > 0 && bounds.right > 0 && bounds.bottom > 0
        } catch (_: Exception) {
            false
        }
    }

    private fun findEnclosingCardContainer(
        acceptNode: AccessibilityNodeInfo,
        root: AccessibilityNodeInfo
    ): AccessibilityNodeInfo {
        var current: AccessibilityNodeInfo = acceptNode
        var best: AccessibilityNodeInfo = acceptNode
        val screenBounds = Rect()
        val nodeBounds = Rect()
        try {
            root.getBoundsInScreen(screenBounds)
        } catch (_: Exception) {
            return root
        }

        for (depth in 0 until 8) {
            val parent = try { current.parent } catch (_: Exception) { null } ?: break
            try {
                parent.getBoundsInScreen(nodeBounds)
                val fillsAlmostWholeScreen =
                    screenBounds.width() > 0 &&
                        screenBounds.height() > 0 &&
                        nodeBounds.width() >= (screenBounds.width() * 0.96).toInt() &&
                        nodeBounds.height() >= (screenBounds.height() * 0.92).toInt()

                if (fillsAlmostWholeScreen) {
                    if (looksLikeOrderCard(best)) return best
                    return parent
                }

                current = parent
                best = parent

                val checkTexts = ArrayList<String>(24)
                collectVisibleTexts(parent, checkTexts, 0)
                var hasFare = false
                var hasDist = false
                for (t in checkTexts) {
                    if (!hasFare && QUICK_FARE_HINT.containsMatchIn(t)) hasFare = true
                    if (!hasDist && QUICK_DIST_HINT.containsMatchIn(t)) hasDist = true
                    if (hasFare && hasDist) break
                }
                if (hasFare && hasDist) {
                    val parsed = RapidoParser.parse(checkTexts)
                    if (parsed.baseFare != null && parsed.pickupKm != null && parsed.tripKm != null) {
                        return parent
                    }
                }
            } catch (_: Exception) {
                break
            }
        }

        return if (looksLikeOrderCard(best)) best else root
    }

    private fun looksLikeOrderCard(node: AccessibilityNodeInfo): Boolean {
        val texts = ArrayList<String>(20)
        collectVisibleTexts(node, texts, 0)
        var hasFare = false
        var hasDist = false
        for (t in texts) {
            if (!hasFare && QUICK_FARE_HINT.containsMatchIn(t)) hasFare = true
            if (!hasDist && QUICK_DIST_HINT.containsMatchIn(t)) hasDist = true
            if (hasFare && hasDist) return true
        }
        return false
    }

    private fun collectVisibleTexts(
        node: AccessibilityNodeInfo?,
        out: MutableList<String>,
        depth: Int
    ) {
        if (node == null || depth > 20 || out.size >= MAX_CARD_NODES) return
        try {
            val raw = node.text?.toString()?.ifBlank { null }
                ?: node.contentDescription?.toString()?.takeIf { !it.equals("null", ignoreCase = true) }
            if (!raw.isNullOrBlank()) {
                // Split multiline TextViews/contentDescriptions so "0.6 Km\nD Mart..." parses cleanly.
                for (part in raw.split('\n', '\r')) {
                    if (out.size >= MAX_CARD_NODES) break
                    val trimmed = part.trim()
                    if (trimmed.isNotEmpty()) out.add(trimmed)
                }
            }

            val count = node.childCount
            for (i in 0 until count) {
                if (out.size >= MAX_CARD_NODES) break
                val child = try { node.getChild(i) } catch (_: Exception) { null }
                collectVisibleTexts(child, out, depth + 1)
            }
        } catch (_: Exception) {
        }
    }

    private fun tryPerformClick(node: AccessibilityNodeInfo): Boolean {
        val maxButtonHeightPx = (160 * resources.displayMetrics.density).toInt()
        val rect = Rect()
        var current: AccessibilityNodeInfo? = node
        for (i in 0 until 4) {
            val n = current ?: break
            try {
                n.getBoundsInScreen(rect)
                // Stop climbing if the ancestor is taller than a button (prevents clicking the whole card).
                if (i > 0 && rect.height() > maxButtonHeightPx) break
                if (n.isClickable && n.isEnabled) {
                    if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true
                    }
                }
                current = n.parent
            } catch (_: Exception) {
                break
            }
        }
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (_: Exception) {
            false
        }
    }

    private fun tryGestureTap(node: AccessibilityNodeInfo): Boolean {
        val rect = Rect()
        return try {
            node.getBoundsInScreen(rect)
            tryGestureTapBounds(rect)
        } catch (_: Exception) {
            false
        }
    }

    private fun tryGestureTapBounds(rect: Rect): Boolean {
        return try {
            if (rect.width() <= 0 || rect.height() <= 0) return false
            val x = rect.exactCenterX()
            val y = rect.exactCenterY()
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 45L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        } catch (_: Exception) {
            false
        }
    }

    private fun cancelPendingAccept() {
        val r = pendingRunnable
        if (r != null) {
            mainHandler.removeCallbacks(r)
            pendingRunnable = null
        }
        pendingSignature = ""
        cancelGestureVerify()
    }

    private fun saveDiagAsync(msg: String) {
        val ctx = applicationContext
        val stamped = "${diagTimeFmt.format(Date())} · $msg"
        bgExecutor.execute {
            RideLogStore.saveDiagnostic(ctx, stamped)
        }
    }

    private fun saveRawAsync(lines: List<String>) {
        val ctx = applicationContext
        val copy = ArrayList(lines)
        bgExecutor.execute {
            RideLogStore.saveLastRawCard(ctx, copy)
        }
    }

    private fun logAsync(
        ride: ParsedRide,
        config: FilterConfig,
        status: String,
        reason: String,
        reactionMs: Long,
        rawSnapshot: List<String>
    ) {
        val ctx = applicationContext
        val entry = RideLogEntry(
            timestampMs = System.currentTimeMillis(),
            status = status,
            fareText = ride.summaryFare(),
            pickupKm = ride.pickupKm,
            tripKm = ride.tripKm,
            ratePerKm = ride.ratePerKm(config.includeBoostInFare, config.includePickupInKm),
            serviceLabel = ride.serviceKind.label,
            dropPreview = ride.dropText,
            reason = reason,
            reactionMs = reactionMs
        )
        bgExecutor.execute {
            if (rawSnapshot.isNotEmpty()) {
                RideLogStore.saveLastRawCard(ctx, rawSnapshot)
            }
            RideLogStore.append(ctx, entry)
        }
    }

    private fun speakAfterAction(ride: ParsedRide, config: FilterConfig, isDryRun: Boolean) {
        if (!config.voiceEnabled || !ttsReady) return
        bgExecutor.execute {
            try {
                applyTtsLanguage(config.voiceLanguage)
                val fare = ride.effectiveFare(config.includeBoostInFare) ?: 0
                val pickup = ride.pickupKm?.let { String.format(Locale.US, "%.1f", it) } ?: "?"
                val trip = ride.tripKm?.let { String.format(Locale.US, "%.1f", it) } ?: "?"
                val shortDrop = ride.dropText
                    .substringBefore(',')
                    .substringBefore('-')
                    .trim()
                    .take(28)

                val msg = if (config.voiceLanguage == "hi") {
                    val prefix = if (isDryRun) "टेस्ट मैच" else "राइड एक्सेप्ट हुई"
                    "$prefix, $fare रुपये, पिकअप $pickup किलोमीटर, ड्रॉप $trip किलोमीटर${if (shortDrop.isNotEmpty()) ", $shortDrop" else ""}"
                } else {
                    val prefix = if (isDryRun) "Test match" else "Accepted"
                    "$prefix, rupees $fare, pickup $pickup km, trip $trip km${if (shortDrop.isNotEmpty()) ", $shortDrop" else ""}"
                }
                tts?.speak(msg, TextToSpeech.QUEUE_FLUSH, null, "rapido_alert")
            } catch (_: Exception) {
            }
        }
    }

    override fun onInterrupt() {
        cancelPendingAccept()
    }

    override fun onDestroy() {
        cancelPendingAccept()
        isServiceConnected = false
        if (instance === this) instance = null
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        bgExecutor.shutdownNow()
        super.onDestroy()
    }
}
