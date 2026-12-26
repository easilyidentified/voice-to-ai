package com.easilyidentified.voicetoai

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.widget.Toast

/**
 * Transparent and in front while the user speaks. As the visible, focused app it may use the
 * microphone and the clipboard without a microphone foreground service. It listens only while shown.
 */
class PanelActivity : Activity(), PanelView.Events {
    private val transcript = Transcript()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var dictation: Dictation
    private lateinit var clipboard: ClipboardBox
    private lateinit var view: PanelView

    /** Shown until the next words arrive. */
    private var message: String? = null
        set(value) {
            field = value
            messageText = transcript.text
        }
    private var messageText = ""
    private var sending = false
    private var sent = false
    private var closed = false
    private var whenImageReady: (() -> Unit)? = null
    private var hovered = Hit(Target.EMPTY)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (PanelLink.cancelled || savedInstanceState != null) { // released before the panel appeared, or restored later
            closed = true
            return finish()
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            closed = true
            Toast.makeText(this, "먼저 마이크 권한을 허용해 주세요", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return finish()
        }
        clipboard = ClipboardBox(this, ::clipboardChanged)
        dictation = Dictation(
            this, transcript,
            holding = { PanelLink.holding },
            onReady = { view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) },
            onChange = ::render,
        )
        view = PanelView(this, chosenApps(this), this)
        setContentView(view)
        if (android.os.Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        PanelLink.panel = this
        if (!PanelLink.holding) enterTapMode()
        dictation.start()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !closed) clipboard.refreshKind()
    }

    override fun onPause() {
        super.onPause()
        if (isFinishing) cleanUp()
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) finish() // another app or the lock screen took over
        cleanUp()
    }

    /** Runs once, however the panel ends. The speech goes to the history even after a cancel. */
    private fun cleanUp() {
        if (closed) return
        closed = true
        handler.removeCallbacksAndMessages(null)
        dictation.destroy()
        clipboard.close(sent)
        Store(this).run { history = addToHistory(history, HistoryEntry(System.currentTimeMillis(), transcript.text.trim())) }
        PanelLink.panel = null
        ButtonService.instance?.setButtonVisible(true)
    }

    // The finger that still rests on the floating button

    fun hover(rawX: Float, rawY: Float): Target {
        val hit = view.targetAt(rawX, rawY)
        if (hit != hovered) {
            hovered = hit
            handler.removeCallbacks(clipboardDwell)
            view.highlight(hit)
            if (hit.target != Target.EMPTY) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            // A finger that only passes over the box on its way must not switch it.
            if (hit.target == Target.CLIPBOARD) handler.postDelayed(clipboardDwell, CLIPBOARD_DWELL_MS)
        }
        return hit.target
    }

    private val clipboardDwell = Runnable { onClipboard() }

    fun release(outcome: Outcome) {
        handler.removeCallbacks(clipboardDwell)
        view.highlight(Hit(Target.EMPTY))
        val app = hovered.app
        when {
            outcome == Outcome.CANCEL -> finish()
            outcome == Outcome.SEND && app != null -> onApp(app)
            else -> enterTapMode()
        }
    }

    private fun enterTapMode() {
        PanelLink.holding = false
        ButtonService.instance?.setButtonVisible(false)
        render()
    }

    // Taps on the panel

    override fun onCancel() = finish()

    override fun onClipboard() {
        if (sending) return
        message = null
        clipboard.toggle()
    }

    override fun onCopy() {
        copyText(transcript.text)
        message = "말한 글을 복사했습니다"
        render()
    }

    override fun onListenToggle() {
        if (sending) return
        message = null
        view.stopEditing()
        if (dictation.status == Dictation.Status.OFF) dictation.start() else dictation.pause()
    }

    override fun onEditStarted() {
        if (!sending) dictation.pause() // new words must not change the text under the cursor
    }

    override fun onEdited(text: String) = transcript.replace(text)

    override fun onApp(app: AiApp) {
        if (sending) return
        sending = true
        message = null
        dictation.finish {
            if (clipboard.loading) whenImageReady = { send(app) } else send(app)
        }
        render()
    }

    private fun clipboardChanged() {
        if (!clipboard.loading) {
            whenImageReady.also { whenImageReady = null }?.let {
                if (clipboard.error == null) it() else stayOpen("이미지를 읽지 못했습니다. 앱을 다시 누르면 글만 보냅니다.")
            }
        }
        render()
    }

    private fun send(app: AiApp) {
        val speech = transcript.text.trim()
        val image = clipboard.imageUri.takeIf { clipboard.included }
        val text = buildSharedText(speech, clipboard.text.takeIf { clipboard.included })
        if (text.isEmpty() && image == null) return stayOpen("보낼 글이 없습니다. '이어 말하기'를 눌러 말하거나 글을 입력하세요.")

        val intent = Intent(Intent.ACTION_SEND).setPackage(app.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (text.isNotEmpty()) intent.putExtra(Intent.EXTRA_TEXT, text)
        if (image == null) {
            intent.type = "text/plain"
        } else {
            intent.type = clipboard.imageType
            intent.putExtra(Intent.EXTRA_STREAM, image)
            intent.clipData = ClipData.newRawUri("", image)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (packageManager.queryIntentActivities(intent, 0).isEmpty()) {
            return stayOpen(
                if (image != null) "${app.label}은(는) 이미지 공유를 받지 않습니다. 클립보드를 끄고 다시 보내세요."
                else "${app.label}을(를) 열 수 없습니다."
            )
        }
        try {
            startActivity(intent)
        } catch (_: RuntimeException) { // removed meanwhile, not allowed, or text too large for an intent
            return stayOpen("${app.label}을(를) 열지 못했습니다. 글이 아주 길면 줄여서 다시 보내세요.")
        }
        sent = true
        if (image != null && speech.isNotEmpty()) ButtonService.instance?.offerCopy(speech)
        finish()
    }

    private fun stayOpen(reason: String) {
        sending = false
        message = reason
        enterTapMode()
    }

    private fun render() {
        if (closed || !::view.isInitialized) return
        val status = dictation.status
        if (transcript.text != messageText) message = null
        val problem = dictation.error
        view.render(
            PanelState(
                holding = PanelLink.holding,
                status = message ?: problem ?: when {
                    sending -> "마지막 말을 정리하는 중…"
                    status == Dictation.Status.LISTENING -> "듣고 있습니다"
                    status == Dictation.Status.OFF -> "마이크 꺼짐"
                    transcript.text.isEmpty() -> "마이크 준비 중…"
                    else -> "이어서 듣는 중…"
                },
                isError = message == null && problem != null,
                recognizer = if (dictation.onDevice) "휴대폰 안에서 음성 인식" else "기본 음성 인식기 사용 (음성이 제공 업체로 전송될 수 있음)",
                text = transcript.text,
                listening = status != Dictation.Status.OFF,
                clipTitle = "클립보드: ${clipboard.kind.label}" + when {
                    clipboard.included -> " · 함께 보냄"
                    clipboard.kind == ClipboardBox.Kind.NONE -> ""
                    else -> " · 보내지 않음"
                },
                clipDetail = clipboard.error ?: when {
                    clipboard.sensitive -> "민감한 내용으로 표시되어 미리 보지 않습니다"
                    clipboard.loading -> "이미지를 가져오는 중…"
                    clipboard.included -> clipboard.text?.take(120)
                    else -> null
                },
                clipThumbnail = clipboard.thumbnail,
                clipOn = clipboard.included,
            )
        )
    }

    private companion object {
        const val CLIPBOARD_DWELL_MS = 250L
    }
}
