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
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.ImageView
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
    private var button: ImageView? = null
    private var copyOffer: TextView? = null
    private val place = overlayParams(Gravity.TOP or Gravity.START)

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        windows = getSystemService(WindowManager::class.java)
        gesture = PressGesture(slop = dp(20).toFloat())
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
        button?.let { applySavedPlace(); windows.updateViewLayout(it, place) }
    }

    /** Hidden while the panel is used hands-free, so that it does not cover the panel. */
    fun setButtonVisible(visible: Boolean) {
        button?.visibility = if (visible) View.VISIBLE else View.GONE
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
        val view = ImageView(this).apply {
            setImageResource(R.drawable.ic_mic)
            setBackgroundResource(R.drawable.bg_button)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "말하기 버튼. 두 번 탭하면 말하기 창이 열립니다"
            setOnClickListener { openPanel(hold = false) }
            setOnTouchListener(::onTouch)
            // At the screen edge the back gesture would otherwise take the touch.
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                v.systemGestureExclusionRects = listOf(Rect(0, 0, v.width, v.height))
            }
        }
        place.width = dp(SIZE_DP)
        place.height = dp(SIZE_DP)
        applySavedPlace()
        windows.addView(view, place)
        button = view
    }

    private fun freeWidth() = (resources.displayMetrics.widthPixels - dp(SIZE_DP)).coerceAtLeast(1)
    private fun freeHeight() = (resources.displayMetrics.heightPixels - dp(SIZE_DP)).coerceAtLeast(1)

    private fun applySavedPlace() {
        val store = Store(this)
        place.x = (store.buttonX * freeWidth()).toInt()
        place.y = (store.buttonY * freeHeight()).toInt()
    }

    private var grabX = 0f
    private var grabY = 0f
    private val holdTimer = Runnable {
        gesture.holdElapsed(SystemClock.uptimeMillis())
        openIfHeld()
    }

    @SuppressLint("ClickableViewAccessibility") // performClick is called for the tap outcome
    private fun onTouch(view: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (PanelLink.panel != null) return true
                PanelLink.holding = false
                gesture.down(e.rawX, e.rawY, e.eventTime)
                grabX = e.rawX - place.x
                grabY = e.rawY - place.y
                handler.postDelayed(holdTimer, gesture.openMs)
            }
            MotionEvent.ACTION_MOVE -> {
                val before = gesture.state
                gesture.move(e.rawX, e.rawY, e.eventTime)
                openIfHeld()
                if (gesture.state == PressGesture.State.MOVING) {
                    if (before != gesture.state) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    place.x = (e.rawX - grabX).toInt().coerceIn(0, freeWidth())
                    place.y = (e.rawY - grabY).toInt().coerceIn(0, freeHeight())
                    windows.updateViewLayout(view, place)
                } else if (gesture.slid) {
                    PanelLink.panel?.hover(e.rawX, e.rawY)
                }
            }
            MotionEvent.ACTION_UP -> {
                val target = if (gesture.slid) PanelLink.panel?.hover(e.rawX, e.rawY) else null
                end(view, gesture.up(target ?: Target.EMPTY, e.eventTime))
            }
            MotionEvent.ACTION_CANCEL -> end(view, gesture.aborted())
        }
        return true
    }

    private fun openIfHeld() {
        if (gesture.state != PressGesture.State.PANEL || PanelLink.holding) return
        button?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        openPanel(hold = true)
    }

    private fun end(view: View, outcome: Outcome) {
        handler.removeCallbacks(holdTimer)
        val wasOpened = PanelLink.holding
        PanelLink.holding = false
        when (outcome) {
            Outcome.MOVED -> Store(this).run {
                buttonX = place.x.toFloat() / freeWidth()
                buttonY = place.y.toFloat() / freeHeight()
            }
            Outcome.NONE -> Unit
            Outcome.OPEN_TAP -> if (wasOpened) PanelLink.panel?.release(outcome) else view.performClick()
            Outcome.SEND, Outcome.CANCEL -> {
                // The panel may still be starting. It closes itself when it finds this flag.
                PanelLink.cancelled = outcome == Outcome.CANCEL
                PanelLink.panel?.release(outcome)
            }
        }
    }

    private fun openPanel(hold: Boolean) {
        if (PanelLink.panel != null) return
        val at = IntArray(2).also { button?.getLocationOnScreen(it) }
        PanelLink.buttonTop = at[1]
        PanelLink.buttonBottom = at[1] + dp(SIZE_DP)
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
            setBackgroundResource(R.drawable.bg_card)
            elevation = dp(6).toFloat()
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
        private const val SIZE_DP = 60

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
    var buttonTop = 0
    var buttonBottom = 0
}
