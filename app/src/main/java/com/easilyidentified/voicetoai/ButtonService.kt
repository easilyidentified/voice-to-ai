package com.easilyidentified.voicetoai

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.TextView
import android.widget.Toast

/**
 * Owns the floating button. It never touches the microphone or the clipboard: Android gives those to
 * a visible, focused app, so [PanelActivity] uses them. The finger that pressed the button keeps
 * reporting to this window, and the service passes its position on to the panel.
 */
class ButtonService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var windows: WindowManager
    private lateinit var gesture: PressGesture
    private var button: LineView? = null
    private var copyOffer: TextView? = null
    private val place = overlayParams(Gravity.TOP)

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        windows = getSystemService(WindowManager::class.java)
        gesture = PressGesture(slop = dp(24).toFloat())
        if (Settings.canDrawOverlays(this)) addButton()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        showNotification() // required after every startForegroundService
        if (button == null) stopSelf()
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        handler.removeCallbacksAndMessages(null)
        button?.let(windows::removeView)
        copyOffer?.let(windows::removeView)
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyPlace()
    }

    /** The window must stay while the finger that opened the panel is down, or the touch would end. */
    fun setLine(drawn: Boolean, touchable: Boolean) {
        button?.run {
            line = drawn
            visibility = if (touchable) View.VISIBLE else View.GONE
        }
    }

    private fun showNotification() {
        val channel = NotificationChannel("button", "떠 있는 버튼", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, SettingsActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, "button")
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("말하기 버튼이 켜져 있습니다")
            .setContentText("눌러서 설정을 열거나 버튼을 끄세요")
            .setContentIntent(open)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notification)
        }
    }

    private fun addButton() {
        val view = LineView(this).apply {
            contentDescription = "말하기 버튼. 두 번 탭하면 말하기 창이 열립니다"
            setOnClickListener { openPanel(hold = false) }
            setOnTouchListener(::onTouch)
        }
        place.width = dp(TOUCH_WIDTH_DP)
        place.height = dp(TOUCH_HEIGHT_DP)
        // Height counts from the top of the screen, as in the panel. Bars at the sides are avoided.
        if (Build.VERSION.SDK_INT >= 30) place.fitInsetsSides = WindowInsets.Side.LEFT or WindowInsets.Side.RIGHT
        else place.flags = place.flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        fillPlace()
        windows.addView(view, place)
        button = view
    }

    fun applyPlace() {
        fillPlace()
        button?.let { it.invalidate(); windows.updateViewLayout(it, place) }
    }

    private fun screenHeight() =
        if (Build.VERSION.SDK_INT >= 30) windows.maximumWindowMetrics.bounds.height() else resources.displayMetrics.heightPixels

    private fun fillPlace() {
        val store = Store(this)
        val density = resources.displayMetrics.density
        val screen = screenHeight() / density
        val center = (store.buttonY * screen).coerceIn(Fan.heights(screen)) * density
        PanelLink.onLeft = store.buttonOnLeft
        PanelLink.centerY = center
        place.gravity = Gravity.TOP or if (store.buttonOnLeft) Gravity.LEFT else Gravity.RIGHT // the edge itself, not start or end
        place.x = if (store.lineInset) gestureZone(store.buttonOnLeft) else 0
        place.y = (center - place.height / 2f).toInt()
    }

    /** Width of the strip at the edge where the back gesture starts. */
    private fun gestureZone(left: Boolean): Int {
        val zone = if (Build.VERSION.SDK_INT >= 30) {
            windows.maximumWindowMetrics.windowInsets.getInsets(WindowInsets.Type.systemGestures()).run { if (left) this.left else right }
        } else 0
        return zone.coerceIn(dp(24), dp(48))
    }

    @SuppressLint("ClickableViewAccessibility") // performClick is called for a short tap
    private fun onTouch(view: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (PanelLink.panel != null) return true
                gesture.down(e.rawX, e.rawY, e.eventTime)
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                openPanel(hold = true)
            }
            MotionEvent.ACTION_MOVE -> if (gesture.pressed) {
                gesture.move(e.rawX, e.rawY)
                PanelLink.panel?.finger(e.rawX, e.rawY, gesture.slid)
            }
            MotionEvent.ACTION_UP -> if (gesture.pressed) {
                gesture.move(e.rawX, e.rawY)
                val target = PanelLink.panel?.finger(e.rawX, e.rawY, gesture.slid)
                end(gesture.up(target ?: Target.EMPTY, e.eventTime), view)
            }
            MotionEvent.ACTION_CANCEL -> {
                if (gesture.pressed && e.eventTime - e.downTime < BACK_GESTURE_MS) moveLineIn()
                end(gesture.aborted(), view)
            }
        }
        return true
    }

    /**
     * The line asks the system to leave its touches alone. Android's own code honours that for overlays,
     * but the documentation does not promise it. If a touch is taken anyway, the line gives way for good.
     */
    private fun moveLineIn() {
        val store = Store(this)
        if (store.lineInset) return
        store.lineInset = true
        applyPlace()
        Toast.makeText(this, "뒤로 가기와 겹쳐서 선을 조금 안쪽으로 옮겼습니다", Toast.LENGTH_LONG).show()
    }

    private fun end(outcome: Outcome, view: View) {
        if (outcome == Outcome.NONE) return
        val wasOpened = PanelLink.holding
        PanelLink.holding = false
        // The panel may still be starting. It closes itself when it finds this flag.
        PanelLink.cancelled = outcome == Outcome.CANCEL
        if (PanelLink.panel == null && !wasOpened && outcome == Outcome.TAP_MODE) view.performClick()
        else PanelLink.panel?.release(outcome)
    }

    private fun openPanel(hold: Boolean) {
        if (PanelLink.panel != null) return
        PanelLink.holding = hold
        PanelLink.cancelled = false
        startActivity(
            Intent(this, PanelActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        )
    }

    /** Some apps may drop the text when an image comes with it, so the speech stays within reach for a while. */
    fun offerCopy(speech: String) {
        removeCopyOffer()
        val view = label("글이 안 보이면 여기를 눌러 '글 복사'", 15f).apply {
            setBackgroundResource(R.drawable.bg_offer)
            gravity = Gravity.CENTER
            minHeight = dp(52)
            setPadding(dp(20), dp(8), dp(20), dp(8))
            setOnClickListener {
                copyText(speech)
                Toast.makeText(context, "말한 글을 복사했습니다", Toast.LENGTH_SHORT).show()
                removeCopyOffer()
            }
        }
        windows.addView(view, overlayParams(Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { y = dp(72) })
        copyOffer = view
        val time = getSystemService(AccessibilityManager::class.java)
            .getRecommendedTimeoutMillis(20_000, AccessibilityManager.FLAG_CONTENT_CONTROLS)
        handler.postDelayed(removeOffer, time.toLong())
    }

    private val removeOffer = Runnable { removeCopyOffer() }

    private fun removeCopyOffer() {
        handler.removeCallbacks(removeOffer)
        copyOffer?.let(windows::removeView)
        copyOffer = null
    }

    private fun overlayParams(where: Int) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = where }

    companion object {
        private const val TOUCH_WIDTH_DP = 40
        private const val TOUCH_HEIGHT_DP = 76 // of the 200dp per edge that Android lets apps reserve
        private const val BACK_GESTURE_MS = 1000

        @SuppressLint("StaticFieldLeak") // cleared in onDestroy
        var instance: ButtonService? = null
            private set

        fun update(context: Context) {
            val intent = Intent(context, ButtonService::class.java)
            if (Store(context).buttonOn && Settings.canDrawOverlays(context)) context.startForegroundService(intent)
            else context.stopService(intent)
        }
    }
}

/** Shared by the button and the panel, which live in the same process and on the main thread. */
@SuppressLint("StaticFieldLeak") // cleared when the panel closes
object PanelLink {
    var panel: PanelActivity? = null
    var holding = false
    var cancelled = false
    var onLeft = false

    /** Centre of the line, in pixels from the top of the screen. */
    var centerY = 0f
}

/** All that is left of the button at rest: a thin, faint line at the screen edge. */
private class LineView(context: Context) : View(context) {
    var line = true
        set(value) {
            field = value
            invalidate()
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
    }

    override fun onDraw(canvas: Canvas) {
        if (!line) return
        paint.color = withAlpha(context.getColor(R.color.node), .45f)
        val near = dp(1).toFloat()
        val far = near + dp(4)
        val half = dp(26)
        val x = if (PanelLink.onLeft) near to far else width - far to width - near
        canvas.drawRoundRect(x.first, height / 2f - half, x.second, height / 2f + half, dp(2).toFloat(), dp(2).toFloat(), paint)
    }
}
