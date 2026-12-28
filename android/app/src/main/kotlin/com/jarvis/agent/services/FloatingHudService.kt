package com.jarvis.agent.services

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import com.jarvis.agent.JarvisApp
import com.jarvis.agent.MainActivity
import com.jarvis.agent.R
import com.jarvis.agent.overlay.FloatingPillView
import com.jarvis.agent.overlay.OverlayPhase
import com.jarvis.agent.overlay.OverlaySnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Skydive-style persistent floating JARVIS orb & minimal expanding voice pill.
 *
 * - Idle state: small 48dp edge-docked orb (mic OFF, animation OFF, ~0% battery drain).
 * - Tap #1: smoothly morphs into floating pill + starts live streaming English STT immediately.
 * - While working: stays interactive over the current app so user can speak follow-ups or "stop".
 * - Tap #2 or spoken "stop": halts audio/LLM/agent immediately and collapses back to edge orb.
 * - Never steals keyboard focus (FLAG_NOT_FOCUSABLE) and dims/passes touches during A11y taps.
 */
class FloatingHudService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var windowManager: WindowManager? = null
    private var pillView: FloatingPillView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var currentAnimator: ValueAnimator? = null
    private var dockedRight: Boolean = true
    private var lastMicFgs: Boolean = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Jarvis Floating Assistant", NotificationManager.IMPORTANCE_LOW)
        )
        startOrUpdateForeground(micActive = false, status = "Tap orb to talk • Mic off")
        _running.value = true

        val app = application as? JarvisApp ?: return
        // Pre-warm STT/TTS/ack cache lazily with microphone CLOSED for instant first-tap latency.
        app.skydiveController.prewarmModelsIdle()

        ensureOverlayAttached()
        observeSession(app)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as? JarvisApp ?: return START_NOT_STICKY
        when (intent?.action) {
            ACTION_STOP -> {
                app.skydiveController.stopSession("hud_notification")
                startOrUpdateForeground(micActive = false, status = "Stopped • Tap orb to resume")
            }
            ACTION_HIDE -> {
                app.skydiveController.collapseNow()
                _running.value = false
                detachOverlay()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_ACTIVATE -> {
                ensureOverlayAttached()
                app.skydiveController.startSession()
            }
            else -> {
                ensureOverlayAttached()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        _running.value = false
        _overlayAttached.value = false
        currentAnimator?.cancel()
        detachOverlay()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    fun setPassThroughForGesture(passThrough: Boolean) {
        val view = pillView ?: return
        val lp = layoutParams ?: return
        val wm = windowManager ?: return
        view.post {
            val flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            val newFlags = if (passThrough) lp.flags or flag else lp.flags and flag.inv()
            if (newFlags != lp.flags) {
                lp.flags = newFlags
                view.alpha = if (passThrough) 0.45f else 1f
                runCatching { wm.updateViewLayout(view, lp) }
            }
        }
    }

    fun currentScreenBounds(): Rect? {
        val view = pillView ?: return null
        val lp = layoutParams ?: return null
        return Rect(lp.x, lp.y, lp.x + view.width, lp.y + view.height)
    }

    private fun observeSession(app: JarvisApp) {
        scope.launch {
            app.skydiveController.state.collect { snap ->
                applySnapshot(snap)
            }
        }
    }

    private fun applySnapshot(snap: OverlaySnapshot) {
        val view = pillView ?: return
        val prevPhase = view.phase
        view.phase = snap.phase
        view.rmsLevel = snap.rmsLevel
        view.micOpen = snap.micOpen
        if (snap.statusText.isNotBlank()) {
            view.statusLine = snap.statusText
        }

        if (prevPhase != snap.phase) {
            val shouldExpand = snap.phase != OverlayPhase.COLLAPSED
            animateMorph(expand = shouldExpand)
            val notifText = when (snap.phase) {
                OverlayPhase.COLLAPSED -> "Tap orb to talk • Mic off"
                OverlayPhase.LISTENING -> "Listening offline (tap pill or say stop)"
                OverlayPhase.THINKING -> "Thinking..."
                OverlayPhase.ACTING -> snap.statusText.ifBlank { "Working..." }
                OverlayPhase.SPEAKING -> "Responding..."
                OverlayPhase.STOPPED -> "Stopped"
                OverlayPhase.NEEDS_PERMISSION -> snap.statusText.ifBlank { "Permission needed" }
            }
            startOrUpdateForeground(micActive = snap.micOpen, status = notifText)
        }
    }

    private fun ensureOverlayAttached() {
        if (pillView != null) return
        if (!Settings.canDrawOverlays(this)) {
            _overlayAttached.value = false
            return
        }
        val wm = getSystemService(WindowManager::class.java)
        windowManager = wm
        val view = FloatingPillView(this)
        val dm = resources.displayMetrics
        val margin = (10 * dm.density).toInt()
        val initialY = (dm.heightPixels * 0.30f).toInt().coerceIn(topSafeInset(), bottomSafeMaxY(view.orbSize()))
        val initialX = dm.widthPixels - view.orbSize() - margin

        val lp = WindowManager.LayoutParams(
            view.orbSize(),
            view.orbSize(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = initialX
            y = initialY
        }

        attachTouchAndDrag(view, lp, wm)
        runCatching {
            wm.addView(view, lp)
            pillView = view
            layoutParams = lp
            _overlayAttached.value = true
        }
    }

    private fun detachOverlay() {
        val view = pillView ?: return
        runCatching { windowManager?.removeView(view) }
        pillView = null
        layoutParams = null
        _overlayAttached.value = false
    }

    private fun attachTouchAndDrag(view: FloatingPillView, lp: WindowManager.LayoutParams, wm: WindowManager) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var startRawX = 0f
        var startRawY = 0f
        var startX = 0
        var startY = 0
        var dragged = false

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startRawX
                    val dy = event.rawY - startRawY
                    if (!dragged && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragged = true
                    }
                    if (dragged) {
                        val dm = resources.displayMetrics
                        lp.x = (startX + dx.toInt()).coerceIn(0, (dm.widthPixels - lp.width).coerceAtLeast(0))
                        lp.y = (startY + dy.toInt()).coerceIn(topSafeInset(), bottomSafeMaxY(lp.height))
                        runCatching { wm.updateViewLayout(view, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragged) {
                        val app = application as? JarvisApp
                        val phase = app?.skydiveController?.onOverlayTap()
                        if (phase == OverlayPhase.NEEDS_PERMISSION) {
                            startActivity(Intent(this, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            })
                        }
                    } else {
                        snapToNearestEdge(view, lp, wm)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun snapToNearestEdge(view: FloatingPillView, lp: WindowManager.LayoutParams, wm: WindowManager) {
        val dm = resources.displayMetrics
        val margin = (10 * dm.density).toInt()
        val midX = lp.x + lp.width / 2
        dockedRight = midX >= dm.widthPixels / 2
        val targetX = if (dockedRight) (dm.widthPixels - lp.width - margin).coerceAtLeast(margin) else margin
        val fromX = lp.x
        ValueAnimator.ofInt(fromX, targetX).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                lp.x = anim.animatedValue as Int
                runCatching { wm.updateViewLayout(view, lp) }
            }
            start()
        }
    }

    private fun animateMorph(expand: Boolean) {
        val view = pillView ?: return
        val lp = layoutParams ?: return
        val wm = windowManager ?: return
        val dm = resources.displayMetrics
        val margin = (10 * dm.density).toInt()

        val startFrac = view.expandFraction
        val endFrac = if (expand) 1f else 0f
        if (abs(startFrac - endFrac) < 0.01f) return

        currentAnimator?.cancel()
        currentAnimator = ValueAnimator.ofFloat(startFrac, endFrac).apply {
            duration = if (expand) 210L else 190L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                view.expandFraction = f
                val newW = (view.orbSize() + (view.expandedWidth() - view.orbSize()) * f).toInt()
                val newH = (view.orbSize() + (view.expandedHeight() - view.orbSize()) * f).toInt()
                lp.width = newW
                lp.height = newH
                lp.x = if (expand) {
                    // Gently center expanded pill near top-center/current side so nothing feels cramped.
                    val centeredX = (dm.widthPixels - newW) / 2
                    val sideX = if (dockedRight) (dm.widthPixels - newW - margin) else margin
                    (sideX + (centeredX - sideX) * f).toInt().coerceIn(margin, (dm.widthPixels - newW - margin).coerceAtLeast(margin))
                } else {
                    val sideX = if (dockedRight) (dm.widthPixels - newW - margin) else margin
                    sideX.coerceIn(margin, (dm.widthPixels - newW - margin).coerceAtLeast(margin))
                }
                lp.y = lp.y.coerceIn(topSafeInset(), bottomSafeMaxY(newH))
                runCatching { wm.updateViewLayout(view, lp) }
            }
            start()
        }
    }

    private fun topSafeInset(): Int = (52 * resources.displayMetrics.density).toInt()

    private fun bottomSafeMaxY(viewHeight: Int): Int {
        val dm = resources.displayMetrics
        val bottomMargin = (110 * dm.density).toInt()
        return (dm.heightPixels - bottomMargin - viewHeight).coerceAtLeast(topSafeInset())
    }

    private fun startOrUpdateForeground(micActive: Boolean, status: String) {
        val notif = buildNotification(status)
        if (_running.value && micActive == lastMicFgs) {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notif)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Upgrade FGS type to microphone ONLY while actively capturing audio.
            val desiredType = if (micActive) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            runCatching {
                startForeground(NOTIF_ID, notif, desiredType)
            }.onFailure {
                // Graceful fallback if OS refuses background FGS type upgrade (still shows notification).
                runCatching { startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) }
            }
            lastMicFgs = micActive
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun buildNotification(status: String): Notification {
        val openPi = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this, 2, Intent(this, FloatingHudService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val hidePi = PendingIntent.getService(
            this, 3, Intent(this, FloatingHudService::class.java).setAction(ACTION_HIDE), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Project Jarvis")
            .setContentText(status)
            .setSmallIcon(R.drawable.ic_jarvis_launcher)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "STOP", stopPi).build())
            .addAction(Notification.Action.Builder(null, "HIDE ORB", hidePi).build())
            .setOngoing(true)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "jarvis_hud_channel"
        const val NOTIF_ID = 7001
        const val ACTION_SHOW_ORB = "com.jarvis.agent.ACTION_SHOW_ORB"
        const val ACTION_ACTIVATE = "com.jarvis.agent.ACTION_ACTIVATE"
        const val ACTION_STOP = "com.jarvis.agent.ACTION_EMERGENCY_STOP"
        const val ACTION_HIDE = "com.jarvis.agent.ACTION_HIDE_ORB"

        @Volatile
        var instance: FloatingHudService? = null
            private set

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        private val _overlayAttached = MutableStateFlow(false)
        val overlayAttached: StateFlow<Boolean> = _overlayAttached.asStateFlow()
    }
}
