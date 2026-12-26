package com.easilyidentified.voicetoai

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.widget.Toast

/**
 * Transparent and in front while the user speaks. As the visible, focused app it may use the
 * microphone and the clipboard without a microphone foreground service. It listens only while shown.
 */
class PanelActivity : Activity(), PanelView.Events {
    private val transcript = Transcript()
    private val log by lazy { SpeechLog(this) }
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
    private var opening: AiApp? = null
    private val sending get() = opening != null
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
            this, transcript, log,
            holding = { PanelLink.holding },
            onReady = { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) },
            onLevel = { view.setLevel(it) },
            onChange = ::render,
        )
        dictation.start() // before the slower rest, so that fewer words are lost
        view = PanelView(this, chosenApps(this), this)
        setContentView(view)
        if (android.os.Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        PanelLink.panel = this
        if (PanelLink.holding) ButtonService.instance?.setLine(drawn = false, touchable = true) else enterTapMode()
        render()
        log.add("panel built")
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
        dictation.destroy()
        log.add("panel closed")
        log.save()
        clipboard.close(sent)
        Store(this).run { history = addToHistory(history, HistoryEntry(System.currentTimeMillis(), transcript.text.trim())) }
        if (PanelLink.panel === this) PanelLink.panel = null
        ButtonService.instance?.setLine(drawn = true, touchable = true)
    }

    // The finger that still rests on the edge line

    fun finger(rawX: Float, rawY: Float, slid: Boolean): Target {
        val hit = view.finger(rawX, rawY, slid)
        if (hit != hovered) {
            hovered = hit
            if (hit.target != Target.EMPTY) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (hit.target == Target.CLIPBOARD) onClipboard() // once each time the finger enters
        }
        return hit.target
    }

    fun release(outcome: Outcome) {
        val app = hovered.app
        view.fingerUp()
        when {
            outcome == Outcome.CANCEL -> finish()
            outcome == Outcome.SEND && app != null -> onApp(app)
            else -> enterTapMode()
        }
    }

    private fun enterTapMode() {
        PanelLink.holding = false
        ButtonService.instance?.setLine(drawn = false, touchable = false)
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

    override fun onButtonMoved(onLeft: Boolean, centerY: Float) {
        Store(this).run {
            buttonOnLeft = onLeft
            buttonY = centerY / view.rootView.height
        }
        ButtonService.instance?.applyPlace()
    }

    override fun onApp(app: AiApp) {
        if (sending) return
        opening = app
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
        if (text.isEmpty() && image == null) return stayOpen("보낼 글이 없습니다. '${if (dictation.error != null) "다시 시도" else "이어 말하기"}'를 눌러 말하거나 글을 입력하세요.")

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
        opening = null
        message = reason
        enterTapMode()
    }

    private fun render() {
        if (closed || !::view.isInitialized) return
        if (transcript.text != messageText) message = null
        val listening = dictation.status == Dictation.Status.LISTENING
        val kind = clipboard.kind
        view.render(
            PanelState(
                holding = PanelLink.holding,
                words = transcript.text,
                placeholder = when {
                    listening -> "듣고 있어요"
                    dictation.status == Dictation.Status.OFF -> "마이크가 꺼져 있어요"
                    else -> "마이크를 켜는 중"
                },
                note = message ?: clipboard.error ?: dictation.error ?: when {
                    dictation.status == Dictation.Status.OFF && !sending && transcript.text.isNotEmpty() -> "마이크 꺼짐"
                    dictation.hearsNothing -> "아직 알아들은 말이 없습니다. " + when {
                        dictation.switched -> "기본 음성 인식기로 바꿔 다시 듣습니다(제공 업체로 전송될 수 있음)"
                        dictation.onDevice -> "다시 듣습니다 · 휴대폰 안에서 인식"
                        else -> "다시 듣습니다 · 기본 음성 인식기(제공 업체로 전송될 수 있음)"
                    }
                    dictation.switched -> "기본 음성 인식기로 바꿨습니다. 음성이 제공 업체로 전송될 수 있음"
                    dictation.onDevice -> "휴대폰 안에서 인식"
                    else -> "기본 음성 인식기 사용. 음성이 제공 업체로 전송될 수 있음"
                },
                listening = dictation.status != Dictation.Status.OFF,
                failed = dictation.error != null,
                clipLabel = when (kind) {
                    ClipboardBox.Kind.NONE -> null
                    ClipboardBox.Kind.TEXT -> "클립보드의 텍스트 함께 보내기"
                    ClipboardBox.Kind.IMAGE -> "클립보드의 이미지 함께 보내기"
                },
                clipOn = clipboard.included,
                clipPreview = when {
                    kind == ClipboardBox.Kind.NONE -> null
                    clipboard.sensitive -> "민감한 내용이라 미리 보지 않습니다"
                    clipboard.loading -> "이미지를 가져오는 중"
                    clipboard.included -> clipboard.text?.take(120)
                    else -> null
                },
                clipThumbnail = clipboard.thumbnail,
                opening = opening,
            )
        )
    }
}
