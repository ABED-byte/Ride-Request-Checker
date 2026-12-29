package com.rapidohelper.autoaccept

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlin.math.abs

/**
 * Optional draggable floating ON/OFF button over Rapido Captain.
 * Android 14–16 compatible: uses foregroundServiceType="specialUse" and TYPE_APPLICATION_OVERLAY.
 */
class FloatingToggleService : Service() {

    private var windowManager: WindowManager? = null
    private var buttonView: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    companion object {
        private const val CHANNEL_ID = "rapido_auto_toggle_channel"
        private const val NOTIFICATION_ID = 4102

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context): Boolean {
            if (!Settings.canDrawOverlays(context)) return false
            val intent = Intent(context, FloatingToggleService::class.java)
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            } catch (_: Exception) {
                false
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, FloatingToggleService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    private val stateListener: (FilterConfig) -> Unit = { cfg ->
        buttonView?.post { updateButtonAppearance(cfg) }
    }

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        FilterStore.watch(applicationContext)
        startForegroundSafely()
        showFloatingButton()
        isRunning = true

        FilterStore.addStateListener(stateListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        buttonView?.let { updateButtonAppearance(FilterStore.get(applicationContext)) }
        return START_STICKY
    }

    private fun startForegroundSafely() {
        createNotificationChannel()
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingOpen = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Auto Ride Accepter")
            .setContentText("Floating ON/OFF button is active")
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentIntent(pendingOpen)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Floating Toggle",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the pause/resume button available over Rapido Captain"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingButton() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val density = resources.displayMetrics.density
        val sizePx = (58 * density).toInt()

        val btn = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            paint.isFakeBoldText = true
            elevation = 8 * density
            contentDescription = "Toggle Auto Ride Accepter"
        }

        updateButtonAppearance(btn, FilterStore.get(applicationContext))

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (16 * density).toInt()
            y = (220 * density).toInt()
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        val tapSlop = (10 * density)

        btn.setOnTouchListener { v: View, event: MotionEvent ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchX
                    val dy = event.rawY - touchY
                    if (abs(dx) > tapSlop || abs(dy) > tapSlop) {
                        moved = true
                    }
                    params.x = initialX + dx.toInt()
                    params.y = initialY + dy.toInt()
                    try {
                        wm.updateViewLayout(v, params)
                    } catch (_: Exception) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val current = FilterStore.get(applicationContext)
                        val updated = FilterStore.setEnabled(applicationContext, !current.enabled)
                        updateButtonAppearance(btn, updated)
                    }
                    true
                }
                else -> false
            }
        }

        buttonView = btn
        layoutParams = params
        try {
            wm.addView(btn, params)
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun updateButtonAppearance(cfg: FilterConfig) {
        val btn = buttonView ?: return
        updateButtonAppearance(btn, cfg)
    }

    private fun updateButtonAppearance(btn: TextView, cfg: FilterConfig) {
        val color = when {
            !cfg.enabled -> Color.parseColor("#334155")
            cfg.dryRunMode -> Color.parseColor("#D97706")
            else -> Color.parseColor("#15803D")
        }
        val label = when {
            !cfg.enabled -> "OFF"
            cfg.dryRunMode -> "TEST"
            else -> "ON"
        }
        val strokeColor = if (cfg.enabled) Color.WHITE else Color.parseColor("#94A3B8")
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setStroke((2 * resources.displayMetrics.density).toInt(), strokeColor)
        }
        btn.background = bg
        btn.text = label
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        FilterStore.removeStateListener(stateListener)
        val view = buttonView
        val wm = windowManager
        if (view != null && wm != null) {
            try {
                wm.removeView(view)
            } catch (_: Exception) {
            }
        }
        buttonView = null
        layoutParams = null
        super.onDestroy()
    }
}
