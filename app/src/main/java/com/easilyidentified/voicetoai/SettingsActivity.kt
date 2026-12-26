package com.easilyidentified.voicetoai

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {
    private lateinit var setup: LinearLayout
    private lateinit var appList: LinearLayout
    private lateinit var speechInfo: TextView
    private lateinit var speechChoices: LinearLayout
    private var supportCheck: SpeechRecognizer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setup = column()
        appList = column()
        speechInfo = label("")
        speechChoices = column()
        val page = column().apply {
            setPadding(dp(20), dp(12), dp(20), dp(32))
            addView(label(getString(R.string.app_name), 28f).apply { isAccessibilityHeading = true })
            heading("1. 준비")
            addView(setup)
            heading("2. 쓰는 법")
            addView(label(HOW_TO))
            heading("3. 보낼 AI 앱")
            addView(appList)
            heading("4. 음성 인식")
            addView(speechChoices)
            addView(speechInfo)
            addView(button("음성 인식 기록 복사") {
                val logs = Store(context).speechLogs
                if (logs.isNotEmpty()) copyText("지금 ko-KR: ${Store(context).koreanSupport}\n\n" + logs.joinToString("\n\n"))
                Toast.makeText(context, if (logs.isNotEmpty()) "복사했습니다" else "아직 기록이 없습니다. 버튼으로 한 번 말한 뒤 다시 누르세요.", Toast.LENGTH_SHORT).show()
            }, wide(dp(8)))
            addView(label("말이 빠지거나 인식이 안 되는 문제를 찾을 때 씁니다. 최근 10번 사용의 시각, 순서, 시간, 글자 수, 오류 번호와 기종만 들어 있고 말한 내용은 없습니다. 복사하기 전에는 휴대폰에만 있습니다.", 14f, R.color.text_dim))
            heading("5. 말한 기록")
            addView(label("최근 ${HISTORY_LIMIT}개를 이 휴대폰에만 저장합니다. 취소한 말도 남습니다. 클립보드 내용은 저장하지 않습니다."))
            addView(button("기록 보기") { startActivity(Intent(context, HistoryActivity::class.java)) }, wide(dp(4)))
        }
        setContentView(ScrollView(this).apply { addView(page); fitsSystemWindows = true })
    }

    override fun onResume() {
        super.onResume()
        showSetup()
        showApps()
        speechChoices.removeAllViews()
        speechChoices.addView(recognizerChoices()) // the panel may have changed the choice
        showSpeechInfo()
        checkKoreanModel()
    }

    override fun onPause() {
        endSupportCheck() // the panel may open now, and only one recogniser may be alive
        super.onPause()
    }

    private fun endSupportCheck() {
        supportCheck?.destroy()
        supportCheck = null
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        val name = permissions.firstOrNull() ?: return
        // After repeated refusals Android no longer asks, so the only way left is the app info screen.
        if (results.firstOrNull() == PackageManager.PERMISSION_DENIED && !shouldShowRequestPermissionRationale(name)) openAppInfo()
    }

    private fun granted(name: String) = checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED

    private fun packageUri() = Uri.fromParts("package", packageName, null)

    private fun openAppInfo() = startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri()))

    private fun LinearLayout.heading(text: String) =
        addView(label(text, 20f).apply { isAccessibilityHeading = true }, wide(dp(24)))

    private fun showSetup() {
        val mic = granted(Manifest.permission.RECORD_AUDIO)
        val overlay = Settings.canDrawOverlays(this)
        setup.removeAllViews()
        step("① 마이크", mic, "말을 글로 바꾸는 데 필요합니다.") {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        }
        step("② 다른 앱 위에 표시", overlay, "버튼을 띄우는 데 필요합니다. 목록에서 '말로 AI'를 찾아 켜세요.") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri()))
        }
        if (!overlay) {
            setup.addView(label("②가 회색이거나 '제한된 설정'이라고 나오면: 앱 정보 → 오른쪽 위 ⋮ → '제한된 설정 허용'을 누른 뒤 다시 켜세요.", 14f, R.color.text_dim), wide(dp(4)))
            setup.addView(button("앱 정보 열기") { openAppInfo() }, wide())
        }
        if (Build.VERSION.SDK_INT >= 33) {
            step("③ 알림 (선택)", granted(Manifest.permission.POST_NOTIFICATIONS), "버튼이 켜져 있다는 알림을 보여 줍니다. 없어도 됩니다.") {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            }
        }
        val store = Store(this)
        if (store.buttonOn && !(mic && overlay)) store.buttonOn = false
        ButtonService.update(this)
        @Suppress("UseSwitchCompatOrMaterialCode") // no AppCompat in this app
        val switch = Switch(this).apply {
            text = "가장자리 버튼 켜기"
            textSize = 18f
            minHeight = dp(56)
            isEnabled = mic && overlay
            isChecked = store.buttonOn
            setOnCheckedChangeListener { _, on ->
                store.buttonOn = on
                ButtonService.update(context)
            }
        }
        setup.addView(switch, wide(dp(12)))
        @Suppress("UseSwitchCompatOrMaterialCode")
        val inset = Switch(this).apply {
            text = "선을 조금 안쪽에 두기"
            textSize = 16f
            minHeight = dp(56)
            isChecked = store.lineInset
            setOnCheckedChangeListener { _, on ->
                store.lineInset = on
                ButtonService.instance?.applyPlace()
            }
        }
        setup.addView(inset, wide())
        setup.addView(label("버튼을 밀 때 '뒤로 가기'가 함께 눌리면 켜세요. 겹침이 감지되면 저절로 켜집니다.", 14f, R.color.text_dim))
        if (!switch.isEnabled) setup.addView(label("①과 ②를 허용하면 켤 수 있습니다.", 14f, R.color.text_dim))
        else setup.addView(label("휴대폰을 다시 켠 뒤에는 이 앱을 한 번 열어 주세요.", 14f, R.color.text_dim))
    }

    private fun step(name: String, done: Boolean, why: String, action: () -> Unit) {
        setup.addView(label(if (done) "$name · 허용됨" else name, 17f), wide(dp(12)))
        if (!done) {
            setup.addView(label(why, 14f, R.color.text_dim))
            setup.addView(button("허용하기") { action() }.apply { contentDescription = "$name 허용하기" }, wide())
        }
    }

    private fun showApps(focusTag: String? = null) {
        val installed = installedShareApps(this)
        val chosen = (Store(this).chosenPackages ?: PRESELECTED)
            .mapNotNull { name -> installed.find { it.packageName == name } }.take(Fan.MAX_APPS)
        fun save(list: List<AiApp>, tag: String) {
            Store(this).chosenPackages = list.map { it.packageName }
            showApps(tag)
        }
        appList.removeAllViews()
        appList.addView(label("말하기 창에 이 순서로 나옵니다. 최대 ${Fan.MAX_APPS}개.", 14f, R.color.text_dim))
        if (chosen.isEmpty()) appList.addView(label("아직 고른 앱이 없습니다. 아래에서 추가하세요."), wide(dp(8)))
        chosen.forEachIndexed { i, app ->
            val row = appRow(app)
            fun move(to: Int) = save(chosen.toMutableList().apply { add(to, removeAt(i)) }, "${app.packageName}/remove")
            row.addView(small("▲", "${app.label} 위로", i > 0) { move(i - 1) })
            row.addView(small("▼", "${app.label} 아래로", i < chosen.lastIndex) { move(i + 1) })
            row.addView(small("빼기", "${app.label} 빼기", true) { save(chosen - app, "${app.packageName}/add") }
                .apply { tag = "${app.packageName}/remove" })
            appList.addView(row, wide())
        }
        appList.addView(label("추가할 수 있는 앱", 16f, R.color.text_dim).apply { isAccessibilityHeading = true }, wide(dp(16)))
        val names = chosen.map { it.packageName }
        for (app in installed.filter { it.packageName !in names }) {
            val row = appRow(app)
            row.addView(small("추가", "${app.label} 추가", true) {
                if (chosen.size >= Fan.MAX_APPS) Toast.makeText(this, "최대 ${Fan.MAX_APPS}개까지 고를 수 있습니다", Toast.LENGTH_SHORT).show()
                else save(chosen + app, "${app.packageName}/remove")
            }.apply { tag = "${app.packageName}/add" })
            appList.addView(row, wide())
        }
        // The list was rebuilt, so put the screen reader back on the row the user was on.
        focusTag?.let { appList.findViewWithTag<View>(it) }?.let { v ->
            v.post { v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
        }
    }

    private fun appRow(app: AiApp) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(56)
        addView(ImageView(context).apply { setImageDrawable(app.icon) }, LinearLayout.LayoutParams(dp(36), dp(36)))
        addView(label(app.label).apply { setPadding(dp(12), 0, dp(4), 0) }, share())
    }

    private fun small(text: String, description: String, enabled: Boolean, onClick: () -> Unit) =
        button(text) { onClick() }.apply {
            contentDescription = description
            isEnabled = enabled
            minimumWidth = dp(52)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }

    private fun recognizerChoices() = RadioGroup(this).apply {
        val offered = RecognizerChoice.entries.filter { it != RecognizerChoice.SAMSUNG || samsungRecognizer(context) != null }
        for (choice in offered) addView(RadioButton(context).apply {
            id = choice.ordinal + 1
            text = choice.label + if (choice == RecognizerChoice.SAMSUNG && !Store(context).samsungWorked) " (시험용)" else ""
            textSize = 16f
            minHeight = dp(48)
            isEnabled = choice != RecognizerChoice.ON_DEVICE || hasOnDevice(context)
        }, wide())
        check(Store(context).recognizerChoice.ordinal + 1)
        setOnCheckedChangeListener { _, id ->
            Store(context).recognizerChoice = RecognizerChoice.entries[id - 1]
            Store(context).samsungRefused = 0
            showSpeechInfo()
        }
    }

    private fun showSpeechInfo() {
        val refused = Store(this).samsungRefused
        val refusal = if (refused == 0) "" else "삼성 인식기가 이 앱을 받아 주지 않아(오류 $refused) 기본 인식기로 되돌렸습니다. "
        speechInfo.text = refusal + when {
            Store(this).recognizerChoice == RecognizerChoice.SAMSUNG && samsungRecognizer(this) != null ->
                "지금: 삼성 인식기를 씁니다. 음성이 삼성으로 전송될 수 있습니다. 거부되면 기본 인식기로 돌아갑니다."
            Store(this).recognizerChoice == RecognizerChoice.ON_DEVICE ->
                "지금: 휴대폰 안에서만 인식합니다. 잘 안 되어도 기본 음성 인식기로 바꾸지 않습니다." +
                    if (Store(this).onDeviceKorean) "" else " 이 휴대폰에는 한국어 모델이 없는 것으로 보입니다."
            usesOnDevice(this) -> "지금: 휴대폰 안에서 인식합니다. 음성을 밖으로 보내지 않는 방식입니다. 한국어 모델이 없거나 인식이 안 되면 기본 음성 인식기로 바뀌고, 말하기 창에 표시됩니다."
            SpeechRecognizer.isRecognitionAvailable(this) -> (if (Store(this).run { recognizerChoice == RecognizerChoice.AUTO && onDeviceFailed })
                "휴대폰 안 인식이 말을 알아듣지 못해 기본 인식기로 바꿨습니다. 다시 써 보려면 '휴대폰 안'을 고르세요. " else "") + "지금: 휴대폰의 기본 음성 인식기를 씁니다. 음성이 그 인식기의 제공 업체(예: Google, 삼성)로 전송될 수 있습니다."
            else -> "음성 인식기를 찾지 못했습니다. Google 앱이나 'Google 음성 서비스'를 설치하거나 켜 주세요."
        }
    }

    private fun checkKoreanModel() {
        if (Build.VERSION.SDK_INT < 33 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) return
        endSupportCheck()
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
        supportCheck = recognizer
        recognizer.checkRecognitionSupport(koreanSpeechIntent(), mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(support: RecognitionSupport) {
                if (supportCheck === recognizer) endSupportCheck()
                fun List<String>.korean() = any { it.startsWith("ko") }
                Store(this@SettingsActivity).run {
                    onDeviceKorean = support.installedOnDeviceLanguages.korean()
                    koreanSupport = when {
                        onDeviceKorean -> "installed"
                        support.pendingOnDeviceLanguages.korean() -> "pending"
                        support.supportedOnDeviceLanguages.korean() -> "supported, not installed"
                        support.onlineLanguages.korean() -> "online only"
                        else -> "not supported"
                    }
                }
                showSpeechInfo()
            }

            override fun onError(error: Int) { // unknown: the panel tries it and falls back by itself
                Store(this@SettingsActivity).koreanSupport = "check failed, error $error"
                if (supportCheck === recognizer) endSupportCheck()
            }
        })
    }

    private companion object {
        const val HOW_TO = """• 평소에는 화면 오른쪽 끝에 가는 선만 보입니다.

• 누른 채 말하기: 선을 누르면 바로 듣기 시작합니다. 손을 떼지 말고 원하는 AI 쪽으로 조금만 움직여 떼면 그 앱이 열립니다. 아이콘까지 가지 않아도 됩니다. 제자리로 돌아오거나 멀리 벗어나서 떼면 취소됩니다.

• 짧게 누르기: 화면이 열린 채로 있습니다. 손을 떼고 말한 뒤 글을 고치고 아이콘을 누르세요. 빈 곳을 누르면 닫힙니다.

• 버튼 옮기기: 짧게 눌러 화면을 연 다음, 보라색 동그라미를 위아래나 반대쪽 끝으로 끌어 놓으세요. 평소의 선은 끌어도 옮겨지지 않습니다.

• 클립보드: 켜기 전에는 보내지 않습니다. '클립보드의 … 함께 보내기'를 누르거나, 누른 채 그 점 위로 지나가면 켜지고 꺼집니다.

• 전송은 AI 앱에서 직접 누르세요. 이 앱은 대신 누르지 않습니다."""
    }
}
