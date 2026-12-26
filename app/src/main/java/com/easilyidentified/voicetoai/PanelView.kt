package com.easilyidentified.voicetoai

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** What the panel shows. */
data class PanelState(
    val holding: Boolean,
    val words: String,
    /** Shown in place of the words while there are none. */
    val placeholder: String,
    /** One quiet line below the words: a problem, or which recogniser is in use. */
    val note: String,
    val listening: Boolean,
    /** Listening stopped because of a fault. */
    val failed: Boolean,
    /** Null hides the clipboard line. */
    val clipLabel: String?,
    val clipOn: Boolean,
    val clipPreview: String?,
    val clipThumbnail: Bitmap?,
    /** The app that is being opened. */
    val opening: AiApp?,
)

data class Hit(val target: Target, val app: AiApp? = null)

/**
 * Drawing only, after docs/design/mockup.html: app icons fan out from the button like nodes in a graph.
 * Shows a [PanelState], reports taps, and says what the finger points at.
 */
@SuppressLint("ViewConstructor") // never inflated from XML
class PanelView(context: Context, private val apps: List<AiApp>, private val events: Events) : FrameLayout(context) {
    interface Events {
        fun onApp(app: AiApp)
        fun onCancel()
        fun onClipboard()
        fun onCopy()
        fun onListenToggle()
        fun onEditStarted()
        fun onEdited(text: String)
        fun onButtonMoved(onLeft: Boolean, centerY: Float)
    }

    /** A point on a spring. */
    private class Node(val view: View, val radius: Float) {
        var x = 0f
        var y = 0f
        var vx = 0f
        var vy = 0f
        var r = 0f
        var alpha = 0f
    }

    private val d = resources.displayMetrics.density
    private val still = !ValueAnimator.areAnimatorsEnabled() // the system's "remove animations"

    private val ground = context.getColor(R.color.ground)
    private val nodeColor = context.getColor(R.color.node)
    private val lineColor = context.getColor(R.color.line)
    private val accent = context.getColor(R.color.accent)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var onLeft = PanelLink.onLeft
    private val iconY = apps.indices.map { Fan.y(it, apps.size) }
    private val iconX get() = apps.indices.map { Fan.x(it, apps.size, onLeft) }
    private val clipY = Fan.clipY(apps.size)
    private var rendering = false
    private var state: PanelState? = null

    // Children

    private val words = EditText(context).apply {
        background = null
        setPadding(0, dp(4), 0, dp(4))
        textSize = 23f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(context.getColor(R.color.text))
        setHintTextColor(context.getColor(R.color.text_dim))
        gravity = Gravity.TOP or Gravity.START
        minHeight = dp(48)
        setOnFocusChangeListener { _, focused -> if (focused) events.onEditStarted() }
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) { if (!rendering) events.onEdited(s.toString()) }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
    }
    private val note = context.label("", 13f, R.color.text_dim).apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val listenAction = action("") { events.onListenToggle() }
    private val copyAction = action("글 복사") { events.onCopy() }
    private val actions = LinearLayout(context).apply { addView(listenAction); addView(copyAction) }
    private val say = context.column().apply { addView(words, wide()); addView(note, wide()); addView(actions, wide()) }

    private val clipText = context.label("", 14f, R.color.text_dim).apply {
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(48)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setOnClickListener { events.onClipboard() }
    }
    private val preview = context.label("", 13f, R.color.text_dim).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }
    private val thumbnail = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        roundOutline { o, v -> o.setRoundRect(0, 0, v.width, v.height, 6 * d) }
    }
    private val hint = context.label("", 14f, R.color.text_dim).apply {
        gravity = Gravity.CENTER
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private val hub = View(context).apply { contentDescription = "닫기. 끌면 버튼 위치를 옮깁니다" }
    private val nodes = apps.map { app ->
        Node(ImageView(context).apply {
            setImageDrawable(app.icon)
            setPadding(dp(ICON_PADDING), dp(ICON_PADDING), dp(ICON_PADDING), dp(ICON_PADDING))
            roundOutline { o, v -> dp(ICON_PADDING).let { o.setOval(it, it, v.width - it, v.height - it) } }
            contentDescription = "${app.label} 열기"
            setOnClickListener { events.onApp(app) }
        }, ICON_RADIUS)
    }
    private val clip = Node(clipText, 7f)

    /** The circle that grows from the chosen icon. A child, so that it covers the icons but not the hint. */
    private val cover = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            val node = nodes.getOrNull(chosen) ?: return
            paint.style = Paint.Style.FILL
            paint.color = ground
            canvas.drawCircle(node.x, node.y, grow * d, paint)
        }
    }

    // Motion

    private var hubX = 0f
    private var hubY = 0f
    private var dragY: Float? = null
    private var fade = 0f
    private var level = 0f
    private var levelTarget = 0f
    private var chosen = -1
    private var grow = 0f
    private var pointed = -1
    private var fingerX = 0f
    private var fingerY = 0f
    private var fingerSlid = false
    private var imeOpen = false
    private var startedAt = 0L
    private var lastFrame = 0L
    private var running = false

    init {
        setWillNotDraw(false)
        isFocusable = true // takes the first focus, so that the text field does not start editing by itself
        isFocusableInTouchMode = true
        defaultFocusHighlightEnabled = false
        addView(say, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(thumbnail, LayoutParams(dp(88), dp(56)))
        addView(preview, LayoutParams(dp(150), LayoutParams.WRAP_CONTENT))
        addView(clipText, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        for (node in nodes) addView(node.view, LayoutParams(dp(ICON_BOX), dp(ICON_BOX)))
        addView(hub, LayoutParams(dp(HUB_BOX), dp(HUB_BOX)))
        addView(cover, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(hint, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        makeHubMovable()
        setOnApplyWindowInsetsListener { _, insets -> applyInsets(insets); insets }
    }

    private fun action(text: String, onClick: () -> Unit) = context.label(text, 14f, R.color.accent).apply {
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(48)
        minWidth = dp(48)
        setPadding(0, 0, dp(24), 0)
        setOnClickListener { onClick() }
    }

    private fun View.roundOutline(shape: (Outline, View) -> Unit) {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = shape(outline, view)
        }
    }

    // Layout

    private fun applyInsets(insets: WindowInsets) {
        if (Build.VERSION.SDK_INT >= 30) {
            val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            setPadding(i.left, i.top, i.right, i.bottom)
            imeOpen = insets.isVisible(WindowInsets.Type.ime())
        } else {
            @Suppress("DEPRECATION")
            setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
        }
        arrange()
        wake()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw == 0) { // start behind the edge
            hubX = edge() + Fan.mirror(22f, onLeft) * d
            hubY = restY()
            for (n in nodes + clip) { n.x = hubX; n.y = hubY }
        }
        post { arrange(); wake() } // layout parameters must not change during a layout pass
    }

    private fun arrange() {
        val wide = width > height
        (say.layoutParams as LayoutParams).run {
            leftMargin = dp(28)
            rightMargin = dp(28)
            topMargin = dp(if (wide) 8 else 32)
            // In landscape the words share the height with the fan, so they keep to the other side.
            if (wide) if (onLeft) leftMargin = width / 2 else rightMargin = width / 2
        }
        say.requestLayout()
        val bottom = restY() - (if (wide) -40f else if (showClip()) -clipY + 30 else Fan.distance(apps.size) + 30) * d
        words.maxHeight = (bottom - paddingTop - dp(32 + 24 + 48)).toInt().coerceAtLeast(dp(48))
        clipText.maxWidth = (width - paddingLeft - paddingRight - dp(34 + 85 - CLIP_END + 8)).coerceAtLeast(dp(80))
        clipText.setPadding(dp(if (onLeft) CLIP_END + 18 else 8), 0, dp(if (onLeft) 8 else CLIP_END + 18), 0)
        (hint.layoutParams as LayoutParams).bottomMargin = dp(20)
        hint.requestLayout()
    }

    private fun showClip() = state?.clipLabel != null && !imeOpen

    private fun edge() = (if (onLeft) paddingLeft else width - paddingRight).toFloat()

    /** Where the button belongs: level with the line on the edge, but above the keyboard. */
    private fun restY(): Float {
        dragY?.let { return it }
        val at = IntArray(2).also(::getLocationOnScreen)
        return min(PanelLink.centerY - at[1], height - paddingBottom - 130 * d)
    }

    // What the activity uses

    fun render(s: PanelState) {
        val before = state
        state = s
        rendering = true
        if (words.text.toString() != s.words) {
            words.setText(s.words)
            words.setSelection(words.length())
        }
        words.hint = s.placeholder
        note.text = s.note
        listenAction.text = if (s.listening) "듣기 멈춤" else if (s.failed) "다시 시도" else "이어 말하기"
        actions.visibility = if (s.holding || s.opening != null) INVISIBLE else VISIBLE
        copyAction.visibility = if (s.words.isBlank()) GONE else VISIBLE
        clipText.text = s.clipLabel
        clipText.setTextColor(context.getColor(if (s.clipOn) R.color.text else R.color.text_dim))
        val spoken = if (s.clipOn) "켜짐" else "꺼짐"
        if (Build.VERSION.SDK_INT >= 30) clipText.stateDescription = spoken else clipText.contentDescription = "${s.clipLabel}, $spoken"
        preview.text = s.clipPreview
        thumbnail.setImageBitmap(s.clipThumbnail)
        if (s.opening == null) {
            chosen = -1
            grow = 0f
        } else if (chosen < 0) {
            chosen = apps.indexOf(s.opening)
        }
        if (!s.listening) levelTarget = 0f
        if (before?.clipLabel != s.clipLabel) arrange()
        rendering = false
        showHint()
        wake()
    }

    /** The finger that opened the panel is at this point. Returns what a release would do. */
    fun finger(rawX: Float, rawY: Float, slid: Boolean): Hit {
        val at = IntArray(2).also(::getLocationOnScreen)
        fingerX = rawX - at[0]
        fingerY = rawY - at[1]
        fingerSlid = slid
        val dx = (fingerX - (edge() - Fan.mirror(Fan.HUB_INSET, onLeft) * d)) / d
        val dy = (fingerY - restY()) / d
        val onClip = slid && showClip() && hypot(dx - Fan.mirror(Fan.CLIP_X, onLeft), dy - clipY) < 38
        val index = if (slid && !onClip) Fan.aim(dx, dy, apps.size, onLeft) else -1
        if (index != pointed) {
            pointed = index
            showHint()
        }
        wake()
        return when {
            onClip -> Hit(Target.CLIPBOARD)
            index >= 0 -> Hit(Target.APP, apps[index])
            else -> Hit(Target.EMPTY)
        }
    }

    fun fingerUp() {
        fingerSlid = false
        pointed = -1
        showHint()
        wake()
    }

    /** Loudness from 0 to 1. */
    fun setLevel(value: Float) {
        levelTarget = value.coerceIn(0f, 1f)
        wake()
    }

    fun stopEditing() {
        requestFocus()
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
    }

    private fun showHint() {
        val s = state ?: return
        val text = when {
            s.opening != null -> "${s.opening.label} 여는 중"
            pointed >= 0 -> "${apps[pointed].label} 열기"
            apps.isEmpty() -> "설정에서 AI 앱을 먼저 고르세요"
            s.holding -> "원하는 AI 쪽으로 움직이세요"
            imeOpen -> ""
            else -> "AI를 누르세요. 빈 곳을 누르면 닫힙니다"
        }
        if (hint.text.toString() != text) hint.text = text
    }

    // Touches after the panel was left open

    @SuppressLint("ClickableViewAccessibility") // closing is offered to screen readers by the button and by "back"
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            if (words.isFocused) stopEditing() else if (event.y > height * .3f) events.onCancel()
        }
        return true
    }

    @SuppressLint("ClickableViewAccessibility") // performClick is called for a tap
    private fun makeHubMovable() {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downY = 0f
        hub.setOnClickListener { events.onCancel() }
        hub.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> downY = e.rawY
                MotionEvent.ACTION_MOVE -> {
                    val at = IntArray(2).also(::getLocationOnScreen)
                    val left = e.rawX - at[0] < width / 2
                    if (dragY != null || abs(e.rawY - downY) > slop || left != onLeft) {
                        val range = Fan.heights(height / d)
                        dragY = (e.rawY - at[1]).coerceIn(range.start * d, range.endInclusive * d)
                        if (left != onLeft) onLeft = left
                        arrange()
                        wake()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val y = dragY
                    if (y == null) view.performClick() else {
                        val at = IntArray(2).also(::getLocationOnScreen)
                        events.onButtonMoved(onLeft, y + at[1])
                        dragY = null
                    }
                }
                MotionEvent.ACTION_CANCEL -> dragY = null
            }
            true
        }
    }

    // Motion. The numbers are those of the mock-up.

    private val frame = Runnable {
        running = false
        step()
        // With animations removed there is nothing to do until the state changes again.
        if (!still) wake()
    }

    private fun wake() {
        if (running || !isAttachedToWindow || width == 0) return
        running = true
        postOnAnimation(frame)
    }

    private fun step() {
        val now = SystemClock.uptimeMillis()
        if (startedAt == 0L) { startedAt = now; lastFrame = now }
        val dt = min(.032f, (now - lastFrame) / 1000f)
        lastFrame = now
        val time = now - startedAt
        fun ease(rate: Float) = if (still) 1f else min(1f, dt * rate)

        fade += (1 - fade) * ease(12f)
        level += (levelTarget - level) * ease(14f)
        hubX += (edge() - Fan.mirror(Fan.HUB_INSET, onLeft) * d - hubX) * ease(16f)
        hubY += (restY() - hubY) * ease(if (dragY == null) 16f else 40f)
        if (chosen >= 0) grow += (1000 - grow) * (if (still) 1f else min(1f, dt * if (grow < 1) 1f else 5f))
        val leaving = if (chosen >= 0) (1 - grow / 260).coerceAtLeast(0f) else 1f
        val hot = when {
            chosen >= 0 -> chosen
            pointed >= 0 -> pointed
            else -> nodes.indexOfFirst { it.view.isPressed || it.view.isFocused }
        }

        val iconX = iconX
        nodes.forEachIndexed { i, n ->
            val on = still || time > i * 38
            val big = i == hot
            var tx = if (on) hubX + iconX[i] * d else hubX
            var ty = if (on) hubY + iconY[i] * d else hubY
            if (on && !still) {
                if (big && fingerSlid) { // leans towards the finger
                    tx += (fingerX - tx) * .12f
                    ty += (fingerY - ty) * .12f
                }
                tx += sin(time / 1500f + i * 2) * 1.5f * d
                ty += cos(time / 1800f + i * 1.7f) * 1.5f * d
            }
            val target = if (!on) 0f else if (hot >= 0 && !big) .3f else 1f
            n.advance(tx, ty, if (on) n.radius + (if (big) 6 else 0) else 0f, target, dt, ease(14f))
            n.view.run {
                translationX = n.x - width / 2f
                translationY = n.y - height / 2f
                scaleX = n.r / ICON_RADIUS
                scaleY = scaleX
                alpha = n.alpha * leaving
            }
        }

        val clipOn = showClip() && (still || time > nodes.size * 38)
        clip.advance(
            if (clipOn) hubX + Fan.mirror(Fan.CLIP_X, onLeft) * d else hubX,
            if (clipOn) hubY + clipY * d else hubY,
            if (clipOn) clip.radius else 0f, if (clipOn) 1f else 0f, dt, ease(14f),
        )
        clipText.run {
            visibility = if (showClip()) VISIBLE else INVISIBLE
            translationX = if (onLeft) clip.x - CLIP_END * d else clip.x + CLIP_END * d - width
            translationY = clip.y - height / 2f
            alpha = clip.alpha * leaving
        }
        val inner = 28 * d
        for (v in listOf(preview, thumbnail)) {
            v.visibility = if (showClip() && (if (v === preview) !preview.text.isNullOrEmpty() else state?.clipThumbnail != null)) VISIBLE else INVISIBLE
            v.translationX = if (onLeft) width - paddingRight - inner - v.width else paddingLeft + inner
            v.translationY = hubY + (clipY + 26) * d
            v.alpha = clip.alpha * leaving
        }
        // FrameLayout adds its padding to every child, but the positions above are absolute.
        for (v in nodes.map { it.view } + clipText + preview + thumbnail + hub) {
            if (v === hub) {
                v.translationX = hubX - v.width / 2f
                v.translationY = hubY - v.height / 2f
            }
            v.translationX -= v.left
            v.translationY -= v.top
        }
        say.alpha = fade * leaving
        invalidate()
        cover.translationX = -cover.left.toFloat()
        cover.translationY = -cover.top.toFloat()
        cover.invalidate()
    }

    private fun Node.advance(tx: Float, ty: Float, radius: Float, opacity: Float, dt: Float, ease: Float) {
        if (still) {
            x = tx
            y = ty
        } else repeat(2) {
            val h = dt / 2
            vx += ((tx - x) * 170 - vx * 17) * h
            vy += ((ty - y) * 170 - vy * 17) * h
            x += vx * h
            y += vy * h
        }
        r += (radius - r) * ease
        alpha += (opacity - alpha) * ease
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(withAlpha(ground, .97f * fade))
        val leaving = if (chosen >= 0) (1 - grow / 260).coerceAtLeast(0f) else 1f
        val hot = if (chosen >= 0) chosen else if (pointed >= 0) pointed else nodes.indexOfFirst { it.view.isPressed || it.view.isFocused }

        paint.style = Paint.Style.STROKE
        nodes.forEachIndexed { i, n -> line(canvas, n.x, n.y, if (i == hot) accent else lineColor, n.alpha * leaving, 1f) }
        val clipOn = state?.clipOn == true
        if (clipOn) line(canvas, clip.x, clip.y, accent, clip.alpha * leaving, 1f)
        if (fingerSlid && pointed < 0 && chosen < 0) line(canvas, fingerX, fingerY, accent, .7f, 1.5f)
        nodes.getOrNull(hot)?.let {
            ring(canvas, it.x, it.y, 22.5f * it.r / ICON_RADIUS, 2f, it.alpha * leaving)
        }
        if (state?.listening == true && chosen < 0) ring(canvas, hubX, hubY, 18 + level * 10, 1f, .7f - level * .4f)

        paint.style = Paint.Style.FILL
        paint.color = withAlpha(accent, leaving)
        canvas.drawCircle(hubX, hubY, 13 * d, paint)
        if (clip.r > 0) {
            // Filled when the clipboard goes along, otherwise an empty ring.
            paint.style = if (clipOn) Paint.Style.FILL else Paint.Style.STROKE
            paint.strokeWidth = 1.5f * d
            paint.color = withAlpha(if (clipOn) accent else nodeColor, clip.alpha * leaving)
            canvas.drawCircle(clip.x, clip.y, clip.r * d, paint)
        }
    }

    private fun line(canvas: Canvas, x: Float, y: Float, color: Int, alpha: Float, width: Float) {
        paint.strokeWidth = width * d
        paint.color = withAlpha(color, alpha)
        canvas.drawLine(hubX, hubY, x, y, paint)
    }

    private fun ring(canvas: Canvas, x: Float, y: Float, radius: Float, width: Float, alpha: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width * d
        paint.color = withAlpha(accent, alpha)
        canvas.drawCircle(x, y, radius * d, paint)
    }

    private companion object {
        const val ICON_RADIUS = 20f
        const val ICON_PADDING = 4
        const val ICON_BOX = 48 // a 40dp icon with a larger touch target
        const val HUB_BOX = 56
        const val CLIP_END = 24 // from the clipboard dot to the end of its touch target
    }
}

fun withAlpha(color: Int, alpha: Float) = (color and 0xFFFFFF) or ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24)
