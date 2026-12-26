package com.easilyidentified.voicetoai

import android.content.Context
import android.graphics.Bitmap
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout

/** What the panel shows. */
data class PanelState(
    val holding: Boolean,
    val status: String,
    val isError: Boolean,
    val recognizer: String,
    val text: String,
    val listening: Boolean,
    val clipTitle: String,
    val clipDetail: String?,
    val clipThumbnail: Bitmap?,
    val clipOn: Boolean,
)

data class Hit(val target: Target, val app: AiApp? = null)

/**
 * Drawing only: shows a [PanelState], reports taps, and says which target lies under a point.
 * Plain look for now. A new design replaces this file and nothing else.
 */
class PanelView(context: Context, private val apps: List<AiApp>, private val events: Events) : FrameLayout(context) {
    interface Events {
        fun onApp(app: AiApp)
        fun onCancel()
        fun onClipboard()
        fun onCopy()
        fun onListenToggle()
        fun onEditStarted()
        fun onEdited(text: String)
    }

    private val targets = mutableListOf<Pair<View, Hit>>()
    private var rendering = false

    private val status = context.label("", 17f).apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val recognizer = context.label("", 13f, R.color.text_dim)
    private val speech = EditText(context).apply {
        hint = "말하면 여기에 글이 나옵니다"
        textSize = 19f
        setTextColor(context.getColor(R.color.text))
        setHintTextColor(context.getColor(R.color.text_dim))
        setBackgroundResource(R.drawable.bg_box)
        gravity = Gravity.TOP or Gravity.START
        minLines = 2
        maxLines = 7
        setPadding(dp(14), dp(10), dp(14), dp(10))
        setOnFocusChangeListener { _, focused -> if (focused) events.onEditStarted() }
        addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable) { if (!rendering) events.onEdited(s.toString()) }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
    }
    private val clipTitle = context.label("", 15f)
    private val clipDetail = context.label("", 13f, R.color.text_dim).apply { maxLines = 2 }
    private val clipImage = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val clipBox = LinearLayout(context).apply {
        setBackgroundResource(R.drawable.bg_box)
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(56)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        addView(context.column().apply { addView(clipTitle); addView(clipDetail) }, share())
        addView(clipImage, LinearLayout.LayoutParams(dp(44), dp(44)))
        setOnClickListener { events.onClipboard() }
    }
    private val listenButton = context.button("") { events.onListenToggle() }
    private val tapButtons = LinearLayout(context).apply {
        addView(listenButton, share())
        addView(context.button("글 복사") { events.onCopy() }, share())
    }
    private val card = context.column().apply {
        setBackgroundResource(R.drawable.bg_card)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        isClickable = true
    }

    init {
        setBackgroundColor(context.getColor(R.color.scrim))
        // Takes the initial focus, so that the text field does not start editing by itself.
        isFocusable = true
        isFocusableInTouchMode = true
        targets += clipBox to Hit(Target.CLIPBOARD)
        // Icons lie next to the button, so the finger does not cross the clipboard box on its way.
        val head = context.column().apply { addView(status); addView(recognizer) }
        val rows = listOf(head, speech, tapButtons, clipBox, targetGrid())
        for (row in if (buttonInLowerHalf()) rows else listOf(rows[4], rows[3], rows[0], rows[1], rows[2])) {
            card.addView(row, wide(if (card.childCount == 0) 0 else dp(10)).apply { if (row === speech) weight = 1f })
        }
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        setOnApplyWindowInsetsListener { _, insets ->
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(android.view.WindowInsets.Type.systemBars() or
                    android.view.WindowInsets.Type.ime() or android.view.WindowInsets.Type.displayCutout())
                setPadding(i.left, i.top, i.right, i.bottom)
            } else {
                @Suppress("DEPRECATION")
                setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            place()
            insets
        }
    }

    private var holding = true

    private fun buttonInLowerHalf() =
        (PanelLink.buttonTop + PanelLink.buttonBottom) / 2 > resources.displayMetrics.heightPixels / 2

    /** While the button is held the card stays clear of it. Afterwards it sits at the bottom, above the keyboard. */
    private fun place() {
        val below = !buttonInLowerHalf()
        val params = card.layoutParams as LayoutParams
        val gap = dp(16)
        val screen = rootView.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val room = if (below) screen - PanelLink.buttonBottom else PanelLink.buttonTop
        val clear = holding && room >= dp(330)
        params.gravity = if (clear && below) Gravity.TOP else Gravity.BOTTOM
        params.topMargin = if (clear && below) (PanelLink.buttonBottom + gap - paddingTop).coerceAtLeast(0) else gap
        params.bottomMargin = if (clear && !below) (screen - PanelLink.buttonTop + gap - paddingBottom).coerceAtLeast(0) else dp(8)
        params.leftMargin = dp(8)
        params.rightMargin = dp(8)
        card.layoutParams = params
    }

    private fun targetGrid(): View {
        val cells = apps.map { cell(it.label, "${it.label}(으)로 보내기", it.icon, Hit(Target.APP, it)) { events.onApp(it) } } +
            cell("취소", "취소", context.getDrawable(R.drawable.ic_close)!!, Hit(Target.CANCEL)) { events.onCancel() }
        return context.column().apply {
            for (row in cells.chunked(4)) {
                addView(LinearLayout(context).apply {
                    row.forEach { addView(it, share()) }
                    repeat(4 - row.size) { addView(View(context), share()) }
                }, wide())
            }
        }
    }

    private fun cell(name: String, description: String, icon: android.graphics.drawable.Drawable, hit: Hit, onClick: () -> Unit) =
        context.column().apply {
            setBackgroundResource(R.drawable.bg_target)
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(8), dp(4), dp(6))
            addView(ImageView(context).apply { setImageDrawable(icon) }, LinearLayout.LayoutParams(dp(46), dp(46)))
            addView(context.label(name, 13f).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, wide(dp(2)))
            contentDescription = description
            setOnClickListener { onClick() }
            targets += this to hit
        }

    fun render(s: PanelState) {
        rendering = true
        status.text = s.status
        status.setTextColor(context.getColor(if (s.isError) R.color.error else R.color.text))
        recognizer.text = s.recognizer
        if (speech.text.toString() != s.text) {
            speech.setText(s.text)
            speech.setSelection(speech.length())
        }
        clipTitle.text = s.clipTitle
        clipDetail.text = s.clipDetail
        clipDetail.visibility = if (s.clipDetail == null) GONE else VISIBLE
        clipImage.setImageBitmap(s.clipThumbnail)
        clipImage.visibility = if (s.clipThumbnail == null) GONE else VISIBLE
        clipBox.isActivated = s.clipOn
        clipBox.stateDescriptionCompat(if (s.clipOn) "함께 보냄" else "보내지 않음")
        listenButton.text = if (s.listening) "듣기 멈춤" else "이어 말하기"
        tapButtons.visibility = if (s.holding) GONE else VISIBLE
        if (holding != s.holding) {
            holding = s.holding
            place()
        }
        rendering = false
    }

    private fun View.stateDescriptionCompat(text: String) {
        if (android.os.Build.VERSION.SDK_INT >= 30) stateDescription = text
        else contentDescription = "${clipTitle.text}, $text"
    }

    fun stopEditing() {
        requestFocus()
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
    }

    fun targetAt(rawX: Float, rawY: Float): Hit {
        val at = IntArray(2)
        return targets.firstOrNull { (view, _) ->
            view.getLocationOnScreen(at)
            view.width > 0 && rawX >= at[0] && rawX < at[0] + view.width && rawY >= at[1] && rawY < at[1] + view.height
        }?.second ?: Hit(Target.EMPTY)
    }

    fun highlight(hit: Hit) {
        for ((view, own) in targets) view.isPressed = own == hit
    }
}
