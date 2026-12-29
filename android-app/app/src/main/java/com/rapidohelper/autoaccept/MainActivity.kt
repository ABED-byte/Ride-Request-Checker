package com.rapidohelper.autoaccept

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Simple, high-contrast control panel with zero extra layout XML overhead.
 * Android 16 (API 36) compatible: mandatory edge-to-edge insets, no deprecated onBackPressed().
 */
class MainActivity : AppCompatActivity() {

    private lateinit var masterToggleBtn: Button
    private lateinit var floatingBtn: Button
    private lateinit var statusText: TextView
    private lateinit var accBtn: Button
    private lateinit var overlayBtn: Button
    private lateinit var notifBtn: Button
    private lateinit var batteryBtn: Button
    private lateinit var diagText: TextView
    private lateinit var logContainer: LinearLayout

    private lateinit var dryRunCheck: CheckBox
    private lateinit var minFareInput: EditText
    private lateinit var includeBoostCheck: CheckBox
    private lateinit var minPerKmInput: EditText
    private lateinit var includePickupCheck: CheckBox
    private lateinit var maxPickupInput: EditText
    private lateinit var minTripInput: EditText
    private lateinit var maxTripInput: EditText
    private lateinit var serviceSpinner: Spinner
    private lateinit var requireAllCheck: CheckBox
    private lateinit var preferredInput: EditText
    private lateinit var preferredTargetSpinner: Spinner
    private lateinit var blockedInput: EditText
    private lateinit var blockedTargetSpinner: Spinner
    private lateinit var delayInput: EditText
    private lateinit var voiceCheck: CheckBox
    private lateinit var voiceLangSpinner: Spinner
    private lateinit var debugRawCheck: CheckBox

    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val stateListener: (FilterConfig) -> Unit = { cfg ->
        runOnUiThread {
            updateMasterUi(cfg)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        FilterStore.watch(applicationContext)

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#F1F5F9"))
            clipToPadding = false
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(16)
            setPadding(pad, pad, pad, pad * 2)
        }
        root.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Android 15/16 mandatory edge-to-edge safe padding for status bar, nav bar, and IME
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        buildUi(content)
        setContentView(root)

        loadConfigIntoInputs(FilterStore.get(applicationContext))
        refreshPermissionsUi()
        refreshLogs()

        FilterStore.addStateListener(stateListener)
        RideLogStore.setListener { runOnUiThread { refreshLogs() } }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionsUi()
        updateMasterUi(FilterStore.get(applicationContext))
        refreshLogs()
    }

    override fun onDestroy() {
        FilterStore.removeStateListener(stateListener)
        RideLogStore.setListener(null)
        super.onDestroy()
    }

    private fun buildUi(parent: LinearLayout) {
        // Header
        parent.addView(
            TextView(this).apply {
                text = "Auto Ride Accepter"
                setTextColor(Color.parseColor("#0F172A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                setTypeface(null, Typeface.BOLD)
            }
        )
        parent.addView(
            TextView(this).apply {
                text = "v3.1 · Cross-app Rapido overlay scan (reads only com.rapido.rider)"
                setTextColor(Color.parseColor("#475569"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(2), 0, dp(12))
            }
        )

        // 1. Master control card
        val controlCard = makeCard()
        statusText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(8))
        }
        controlCard.addView(statusText)

        masterToggleBtn = makeButton("START AUTO-ACCEPT", "#15803D").apply {
            setOnClickListener {
                val cfg = FilterStore.get(applicationContext)
                if (!cfg.enabled && !isAccessibilityEnabled()) {
                    Toast.makeText(this@MainActivity, "Enable Accessibility first", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val saved = readInputsIntoConfig(enabledOverride = !cfg.enabled) ?: return@setOnClickListener
                FilterStore.save(applicationContext, saved)
                updateMasterUi(saved)
            }
        }
        controlCard.addView(masterToggleBtn, fullWidthParams(bottomMargin = 8))

        val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        floatingBtn = makeButton("Show Floating Button", "#1E293B").apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setOnClickListener { toggleFloatingButton() }
        }
        val openRapidoBtn = makeButton("Open Rapido", "#D97706").apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setOnClickListener { openRapidoCaptain() }
        }
        quickRow.addView(floatingBtn, weightParams(1f, endMargin = 6))
        quickRow.addView(openRapidoBtn, weightParams(1f, startMargin = 6))
        controlCard.addView(quickRow)

        dryRunCheck = CheckBox(this).apply {
            text = "Test mode only (parse & log matches, DO NOT tap Accept)"
            setTextColor(Color.parseColor("#334155"))
            setPadding(0, dp(8), 0, 0)
        }
        controlCard.addView(dryRunCheck)
        parent.addView(controlCard, cardParams())

        // 2. Permissions card (Android 16 + Motorola Edge 50 Fusion)
        val permCard = makeCard()
        permCard.addView(makeSectionTitle("Setup Permissions (Android 16 / Motorola)"))
        permCard.addView(
            TextView(this).apply {
                text = "Sideloaded APK step: open App Info -> 3 dots (top right) -> Allow restricted settings, then enable Accessibility."
                setTextColor(Color.parseColor("#475569"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(2), 0, dp(8))
            }
        )

        accBtn = makeButton("1. Enable Accessibility Service", "#334155").apply {
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        permCard.addView(accBtn, fullWidthParams(bottomMargin = 6))

        val appInfoBtn = makeButton("Open App Info (for Restricted Settings)", "#64748B").apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setOnClickListener {
                val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", packageName, null)
                }
                startActivity(i)
            }
        }
        permCard.addView(appInfoBtn, fullWidthParams(bottomMargin = 6))

        batteryBtn = makeButton("2. Set Battery to Unrestricted", "#334155").apply {
            setOnClickListener { requestIgnoreBatteryOptimizations() }
        }
        permCard.addView(batteryBtn, fullWidthParams(bottomMargin = 6))

        overlayBtn = makeButton("3. Allow Display Over Other Apps (Optional)", "#334155").apply {
            setOnClickListener {
                val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                startActivity(i)
            }
        }
        permCard.addView(overlayBtn, fullWidthParams(bottomMargin = 6))

        notifBtn = makeButton("4. Allow Notifications (For Floating Toggle)", "#334155").apply {
            setOnClickListener { requestNotificationPermission() }
        }
        permCard.addView(notifBtn, fullWidthParams(bottomMargin = 0))
        parent.addView(permCard, cardParams())

        // 3. Filters card
        val filterCard = makeCard()
        filterCard.addView(makeSectionTitle("Ride Filters (0 = no limit)"))

        minFareInput = makeNumberInput("0", decimal = false)
        filterCard.addView(makeFieldRow("Minimum fare (₹):", minFareInput))

        includeBoostCheck = CheckBox(this).apply {
            text = "Include green +₹ boost/bonus in fare (₹548 + ₹81 = ₹629)"
            setTextColor(Color.parseColor("#334155"))
        }
        filterCard.addView(includeBoostCheck)

        minPerKmInput = makeNumberInput("0", decimal = true)
        filterCard.addView(makeFieldRow("Minimum ₹ per km:", minPerKmInput))

        includePickupCheck = CheckBox(this).apply {
            text = "Include pickup km when calculating ₹/km"
            setTextColor(Color.parseColor("#334155"))
        }
        filterCard.addView(includePickupCheck)

        maxPickupInput = makeNumberInput("0", decimal = true)
        filterCard.addView(makeFieldRow("Max pickup distance (km):", maxPickupInput))

        minTripInput = makeNumberInput("0", decimal = true)
        filterCard.addView(makeFieldRow("Min trip distance (km):", minTripInput))

        maxTripInput = makeNumberInput("0", decimal = true)
        filterCard.addView(makeFieldRow("Max trip distance (km):", maxTripInput))

        serviceSpinner = makeSpinner(listOf("Any (recommended)", "Auto or Auto Boost badge", "Auto Boost only"))
        filterCard.addView(makeFieldRow("Service filter:", serviceSpinner))

        requireAllCheck = CheckBox(this).apply {
            text = "Safety: skip if fare or km can't be read cleanly"
            setTextColor(Color.parseColor("#334155"))
        }
        filterCard.addView(requireAllCheck)

        filterCard.addView(makeLabel("Preferred areas (comma-separated, blank = any):"))
        preferredInput = makeTextInput("e.g. airport, miyapur, kukatpally")
        filterCard.addView(preferredInput, fullWidthParams(bottomMargin = 4))
        preferredTargetSpinner = makeSpinner(listOf("Match in Drop only", "Match in Pickup or Drop"))
        filterCard.addView(preferredTargetSpinner, fullWidthParams(bottomMargin = 8))

        filterCard.addView(makeLabel("Blocked areas (comma-separated, blank = none):"))
        blockedInput = makeTextInput("e.g. tukkuguda, patancheru")
        filterCard.addView(blockedInput, fullWidthParams(bottomMargin = 4))
        blockedTargetSpinner = makeSpinner(listOf("Match in Drop only", "Match in Pickup or Drop"))
        filterCard.addView(blockedTargetSpinner, fullWidthParams(bottomMargin = 8))

        delayInput = makeNumberInput("0", decimal = false)
        filterCard.addView(makeFieldRow("Accept delay ms (0 = instant):", delayInput))

        voiceCheck = CheckBox(this).apply {
            text = "Speak ride details AFTER tapping Accept"
            setTextColor(Color.parseColor("#334155"))
        }
        filterCard.addView(voiceCheck)
        voiceLangSpinner = makeSpinner(listOf("English (India)", "Hindi (India)"))
        filterCard.addView(makeFieldRow("Voice language:", voiceLangSpinner))

        debugRawCheck = CheckBox(this).apply {
            text = "Save last Rapido card raw text (for troubleshooting)"
            setTextColor(Color.parseColor("#334155"))
        }
        filterCard.addView(debugRawCheck)

        val saveBtn = makeButton("Save Filters", "#0F172A").apply {
            setOnClickListener {
                val cfg = readInputsIntoConfig(enabledOverride = null) ?: return@setOnClickListener
                FilterStore.save(applicationContext, cfg)
                Toast.makeText(this@MainActivity, "Filters saved", Toast.LENGTH_SHORT).show()
            }
        }
        filterCard.addView(saveBtn, fullWidthParams(topMargin = 10, bottomMargin = 6))

        val testRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val selfTestBtn = makeButton("Run Parser Self-Test", "#475569").apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setOnClickListener { runSelfTest() }
        }
        val rawBtn = makeButton("View Last Raw Card", "#475569").apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setOnClickListener { showLastRawCard() }
        }
        testRow.addView(selfTestBtn, weightParams(1f, endMargin = 6))
        testRow.addView(rawBtn, weightParams(1f, startMargin = 6))
        filterCard.addView(testRow)

        parent.addView(filterCard, cardParams())

        // 4. Activity log card
        val logCard = makeCard()
        val logHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        logHeader.addView(
            makeSectionTitle("Recent Orders Log"),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val clearBtn = Button(this).apply {
            text = "Clear"
            setTextColor(Color.parseColor("#DC2626"))
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { RideLogStore.clear(applicationContext) }
        }
        logHeader.addView(clearBtn)
        logCard.addView(logHeader)

        diagText = TextView(this).apply {
            text = "Status: waiting for Rapido event"
            setTextColor(Color.parseColor("#0369A1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(2), 0, dp(8))
        }
        logCard.addView(diagText)

        logContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        logCard.addView(logContainer)
        parent.addView(logCard, cardParams())
    }

    private fun loadConfigIntoInputs(cfg: FilterConfig) {
        dryRunCheck.isChecked = cfg.dryRunMode
        minFareInput.setText(cfg.minFare.toString())
        includeBoostCheck.isChecked = cfg.includeBoostInFare
        minPerKmInput.setText(trimNumber(cfg.minPerKm))
        includePickupCheck.isChecked = cfg.includePickupInKm
        maxPickupInput.setText(trimNumber(cfg.maxPickupKm))
        minTripInput.setText(trimNumber(cfg.minTripKm))
        maxTripInput.setText(trimNumber(cfg.maxTripKm))
        serviceSpinner.setSelection(
            when (cfg.serviceFilter) {
                ServiceFilterMode.ANY -> 0
                ServiceFilterMode.AUTO_AND_BOOST -> 1
                ServiceFilterMode.AUTO_BOOST_ONLY -> 2
            }
        )
        requireAllCheck.isChecked = cfg.requireAllFields
        preferredInput.setText(cfg.preferredKeywordsRaw)
        preferredTargetSpinner.setSelection(if (cfg.preferredTarget == AreaMatchTarget.DROP) 0 else 1)
        blockedInput.setText(cfg.blockedKeywordsRaw)
        blockedTargetSpinner.setSelection(if (cfg.blockedTarget == AreaMatchTarget.DROP) 0 else 1)
        delayInput.setText(cfg.acceptDelayMs.toString())
        voiceCheck.isChecked = cfg.voiceEnabled
        voiceLangSpinner.setSelection(if (cfg.voiceLanguage == "hi") 1 else 0)
        debugRawCheck.isChecked = cfg.debugLogNodes
        updateMasterUi(cfg)
    }

    private fun readInputsIntoConfig(enabledOverride: Boolean?): FilterConfig? {
        val current = FilterStore.get(applicationContext)
        val minFare = parseIntSafe(minFareInput.text.toString()) ?: run {
            Toast.makeText(this, "Invalid minimum fare", Toast.LENGTH_SHORT).show()
            return null
        }
        val minPerKm = parseDoubleSafe(minPerKmInput.text.toString()) ?: run {
            Toast.makeText(this, "Invalid minimum ₹/km", Toast.LENGTH_SHORT).show()
            return null
        }
        val maxPickup = parseDoubleSafe(maxPickupInput.text.toString()) ?: run {
            Toast.makeText(this, "Invalid max pickup km", Toast.LENGTH_SHORT).show()
            return null
        }
        val minTrip = parseDoubleSafe(minTripInput.text.toString()) ?: run {
            Toast.makeText(this, "Invalid min trip km", Toast.LENGTH_SHORT).show()
            return null
        }
        val maxTrip = parseDoubleSafe(maxTripInput.text.toString()) ?: run {
            Toast.makeText(this, "Invalid max trip km", Toast.LENGTH_SHORT).show()
            return null
        }
        if (maxTrip > 0.0 && minTrip > maxTrip) {
            Toast.makeText(this, "Min trip km cannot exceed max trip km", Toast.LENGTH_SHORT).show()
            return null
        }
        val delayMs = parseLongSafe(delayInput.text.toString())?.coerceIn(0L, 5000L) ?: run {
            Toast.makeText(this, "Invalid delay ms (0–5000)", Toast.LENGTH_SHORT).show()
            return null
        }

        val serviceMode = when (serviceSpinner.selectedItemPosition) {
            1 -> ServiceFilterMode.AUTO_AND_BOOST
            2 -> ServiceFilterMode.AUTO_BOOST_ONLY
            else -> ServiceFilterMode.ANY
        }

        return FilterConfig(
            enabled = enabledOverride ?: current.enabled,
            dryRunMode = dryRunCheck.isChecked,
            minFare = minFare.coerceAtLeast(0),
            includeBoostInFare = includeBoostCheck.isChecked,
            minPerKm = minPerKm.coerceAtLeast(0.0),
            includePickupInKm = includePickupCheck.isChecked,
            maxPickupKm = maxPickup.coerceAtLeast(0.0),
            minTripKm = minTrip.coerceAtLeast(0.0),
            maxTripKm = maxTrip.coerceAtLeast(0.0),
            serviceFilter = serviceMode,
            requireAllFields = requireAllCheck.isChecked,
            preferredKeywordsRaw = preferredInput.text.toString().trim(),
            preferredTarget = if (preferredTargetSpinner.selectedItemPosition == 0) AreaMatchTarget.DROP else AreaMatchTarget.BOTH,
            blockedKeywordsRaw = blockedInput.text.toString().trim(),
            blockedTarget = if (blockedTargetSpinner.selectedItemPosition == 0) AreaMatchTarget.DROP else AreaMatchTarget.BOTH,
            acceptDelayMs = delayMs,
            voiceEnabled = voiceCheck.isChecked,
            voiceLanguage = if (voiceLangSpinner.selectedItemPosition == 1) "hi" else "en",
            debugLogNodes = debugRawCheck.isChecked
        )
    }

    private fun updateMasterUi(cfg: FilterConfig) {
        val accOk = isAccessibilityEnabled()
        when {
            !accOk -> {
                statusText.text = "Accessibility OFF — enable step 1 below"
                statusText.setTextColor(Color.parseColor("#B91C1C"))
                masterToggleBtn.text = "ENABLE ACCESSIBILITY FIRST"
                setButtonColor(masterToggleBtn, "#64748B")
            }
            cfg.enabled && cfg.dryRunMode -> {
                statusText.text = "ACTIVE (TEST MODE — logging only, no auto-tap)"
                statusText.setTextColor(Color.parseColor("#B45309"))
                masterToggleBtn.text = "STOP AUTO-ACCEPT"
                setButtonColor(masterToggleBtn, "#DC2626")
            }
            cfg.enabled -> {
                statusText.text = "ACTIVE — instantly accepting matching rides"
                statusText.setTextColor(Color.parseColor("#15803D"))
                masterToggleBtn.text = "STOP AUTO-ACCEPT"
                setButtonColor(masterToggleBtn, "#DC2626")
            }
            else -> {
                statusText.text = "PAUSED — ready to start"
                statusText.setTextColor(Color.parseColor("#334155"))
                masterToggleBtn.text = "START AUTO-ACCEPT"
                setButtonColor(masterToggleBtn, "#15803D")
            }
        }
        floatingBtn.text = if (FloatingToggleService.isRunning) "Hide Floating Button" else "Show Floating Button"
    }

    private fun refreshPermissionsUi() {
        val accOk = isAccessibilityEnabled()
        accBtn.text = if (accOk) "1. Accessibility Service: ENABLED" else "1. Enable Accessibility Service"
        setButtonColor(accBtn, if (accOk) "#15803D" else "#334155")

        val batOk = isBatteryUnrestricted()
        batteryBtn.text = if (batOk) "2. Battery: UNRESTRICTED" else "2. Set Battery to Unrestricted"
        setButtonColor(batteryBtn, if (batOk) "#15803D" else "#334155")

        val overlayOk = Settings.canDrawOverlays(this)
        overlayBtn.text = if (overlayOk) "3. Overlay Permission: ALLOWED" else "3. Allow Display Over Other Apps (Optional)"
        setButtonColor(overlayBtn, if (overlayOk) "#15803D" else "#334155")

        val notifOk = isNotificationAllowed()
        notifBtn.text = if (notifOk) "4. Notifications: ALLOWED" else "4. Allow Notifications (For Floating Toggle)"
        setButtonColor(notifBtn, if (notifOk) "#15803D" else "#334155")
    }

    private fun isAccessibilityEnabled(): Boolean {
        if (RapidoAccessibilityService.isServiceConnected) return true
        val expected = ComponentName(this, RapidoAccessibilityService::class.java).flattenToString()
        val enabledList = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabledList)
        while (splitter.hasNext()) {
            if (splitter.next().equals(expected, ignoreCase = true)) return true
        }
        return false
    }

    private fun isBatteryUnrestricted(): Boolean {
        val pm = getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun isNotificationAllowed(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimizations() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!isNotificationAllowed()) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            } else {
                Toast.makeText(this, "Notifications already allowed", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(this, "Not needed on this Android version", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            refreshPermissionsUi()
        }
    }

    private fun toggleFloatingButton() {
        if (FloatingToggleService.isRunning) {
            FloatingToggleService.stop(this)
            floatingBtn.text = "Show Floating Button"
        } else {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Allow 'Display over other apps' first", Toast.LENGTH_LONG).show()
                return
            }
            val started = FloatingToggleService.start(this)
            if (!started) {
                Toast.makeText(this, "Could not start floating button", Toast.LENGTH_SHORT).show()
            } else {
                floatingBtn.text = "Hide Floating Button"
            }
        }
    }

    private fun openRapidoCaptain() {
        val launch = packageManager.getLaunchIntentForPackage(RapidoAccessibilityService.RAPIDO_PACKAGE)
        if (launch != null) {
            startActivity(launch)
        } else {
            Toast.makeText(this, "Rapido Captain (com.rapido.rider) not found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun runSelfTest() {
        val cfg = readInputsIntoConfig(enabledOverride = null) ?: return
        val sampleLines = listOf(
            "Auto Boost",
            "₹548 + ₹81",
            "0.6 Km",
            "D Mart Miyapur - Bollaram Road, Miyapur, BDL Colony, Rangapuram, Hyderabad, Miyapur, 500049",
            "47.4 Km",
            "Shamshabad 2 - Airport - Tukkuguda Bus Stand, Tukkuguda, Telangana, India",
            "Accept"
        )
        val parsed = RapidoParser.parse(sampleLines)
        val decision = FilterEngine.evaluate(parsed, cfg)
        val rateText = parsed.ratePerKm(cfg.includeBoostInFare, cfg.includePickupInKm)
            ?.let { String.format(Locale.US, "₹%.2f/km", it) } ?: "n/a"

        val report = buildString {
            appendLine("Sample: Miyapur -> Shamshabad Airport")
            appendLine("Service: ${parsed.serviceKind.label}")
            appendLine("Fare: ${parsed.summaryFare()}")
            appendLine("Pickup: ${parsed.pickupKm} km")
            appendLine("Trip: ${parsed.tripKm} km")
            appendLine("Rate: $rateText")
            appendLine()
            appendLine("Decision: ${if (decision.shouldAccept) "ACCEPT" else "SKIP"}")
            appendLine("Reason: ${decision.reason}")
        }
        AlertDialog.Builder(this)
            .setTitle("Parser & Filter Self-Test")
            .setMessage(report)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showLastRawCard() {
        val raw = RideLogStore.loadLastRawCard(applicationContext)
        val msg = if (raw.isBlank()) "No Rapido order card captured yet." else raw
        AlertDialog.Builder(this)
            .setTitle("Last Captured Card Text")
            .setMessage(msg)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun refreshLogs() {
        val diag = RideLogStore.loadDiagnostic(applicationContext)
        diagText.text = if (diag.isBlank()) "Last check: waiting for Rapido event" else "Last check: $diag"
        logContainer.removeAllViews()
        val entries = RideLogStore.load(applicationContext)
        if (entries.isEmpty()) {
            logContainer.addView(
                TextView(this).apply {
                    text = "No orders logged yet."
                    setTextColor(Color.parseColor("#64748B"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(0, dp(4), 0, dp(4))
                }
            )
            return
        }

        for (e in entries.take(25)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(8), 0, dp(8))
            }
            val statusColor = when (e.status) {
                "ACCEPTED" -> "#15803D"
                "TEST_MATCH" -> "#B45309"
                "CLICK_FAILED" -> "#DC2626"
                else -> "#475569"
            }
            val tStr = if (e.timestampMs > 0L) timeFmt.format(Date(e.timestampMs)) else ""
            val title = TextView(this).apply {
                text = "$tStr · ${e.status} · ${e.fareText} · ${e.reactionMs} ms"
                setTextColor(Color.parseColor(statusColor))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(null, Typeface.BOLD)
            }
            val detail = TextView(this).apply {
                val p = e.pickupKm?.let { String.format(Locale.US, "%.1f", it) } ?: "?"
                val tr = e.tripKm?.let { String.format(Locale.US, "%.1f", it) } ?: "?"
                val drop = e.dropPreview.take(44)
                text = "P:${p}km · T:${tr}km · ${e.serviceLabel} · ${e.reason}${if (drop.isNotEmpty()) "\n$drop" else ""}"
                setTextColor(Color.parseColor("#334155"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            }
            val divider = View(this).apply {
                setBackgroundColor(Color.parseColor("#E2E8F0"))
            }
            row.addView(title)
            row.addView(detail)
            logContainer.addView(row)
            logContainer.addView(divider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        }
    }

    // --- Tiny UI Helpers ---

    private fun makeCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(14)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#E2E8F0"))
            }
        }
    }

    private fun cardParams(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        }
    }

    private fun makeSectionTitle(title: String): TextView {
        return TextView(this).apply {
            text = title
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(6))
        }
    }

    private fun makeLabel(textStr: String): TextView {
        return TextView(this).apply {
            text = textStr
            setTextColor(Color.parseColor("#334155"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(6), 0, dp(2))
        }
    }

    private fun makeFieldRow(label: String, field: View): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            addView(
                TextView(this@MainActivity).apply {
                    text = label
                    setTextColor(Color.parseColor("#1E293B"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            addView(field, LinearLayout.LayoutParams(dp(140), ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun makeNumberInput(initial: String, decimal: Boolean): EditText {
        return EditText(this).apply {
            setText(initial)
            inputType = if (decimal) {
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            } else {
                InputType.TYPE_CLASS_NUMBER
            }
            setSingleLine(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F8FAFC"))
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), Color.parseColor("#CBD5E1"))
            }
        }
    }

    private fun makeTextInput(hintText: String): EditText {
        return EditText(this).apply {
            hint = hintText
            setSingleLine(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F8FAFC"))
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), Color.parseColor("#CBD5E1"))
            }
        }
    }

    private fun makeSpinner(items: List<String>): Spinner {
        return Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
        }
    }

    private fun makeButton(label: String, hexColor: String): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(null, Typeface.BOLD)
            minHeight = dp(46)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setButtonColor(this, hexColor)
        }
    }

    private fun setButtonColor(btn: Button, hexColor: String) {
        btn.background = GradientDrawable().apply {
            setColor(Color.parseColor(hexColor))
            cornerRadius = dp(8).toFloat()
        }
    }

    private fun fullWidthParams(topMargin: Int = 0, bottomMargin: Int = 0): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            this.topMargin = dp(topMargin)
            this.bottomMargin = dp(bottomMargin)
        }
    }

    private fun weightParams(weight: Float, startMargin: Int = 0, endMargin: Int = 0): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight).apply {
            marginStart = dp(startMargin)
            marginEnd = dp(endMargin)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun trimNumber(v: Double): String {
        return if (v == v.toLong().toDouble()) v.toLong().toString() else v.toString()
    }

    private fun parseIntSafe(raw: String): Int? = raw.trim().ifEmpty { "0" }.toIntOrNull()
    private fun parseLongSafe(raw: String): Long? = raw.trim().ifEmpty { "0" }.toLongOrNull()
    private fun parseDoubleSafe(raw: String): Double? = raw.trim().ifEmpty { "0" }.toDoubleOrNull()
}
