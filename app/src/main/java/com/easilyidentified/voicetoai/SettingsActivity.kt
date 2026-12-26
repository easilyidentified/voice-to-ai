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
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class SettingsActivity : Activity() {
    private lateinit var setup: LinearLayout
    private lateinit var appList: LinearLayout
    private lateinit var speechInfo: TextView
    private var supportCheck: SpeechRecognizer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setup = column()
        appList = column()
        speechInfo = label("")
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
            addView(speechInfo)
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
        showSpeechInfo()
        checkKoreanModel()
    }

    override fun onDestroy() {
        supportCheck?.destroy()
        super.onDestroy()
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
            text = "떠 있는 버튼 켜기"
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
        val chosen = chosenApps(this, installed)
        fun save(list: List<AiApp>, tag: String) {
            Store(this).chosenPackages = list.map { it.packageName }
            showApps(tag)
        }
        appList.removeAllViews()
        appList.addView(label("말하기 창에 이 순서로 나옵니다. 최대 ${MAX_APPS}개.", 14f, R.color.text_dim))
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
                if (chosen.size >= MAX_APPS) Toast.makeText(this, "최대 ${MAX_APPS}개까지 고를 수 있습니다", Toast.LENGTH_SHORT).show()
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

    private fun showSpeechInfo() {
        speechInfo.text = when {
            canUseOnDevice(this) -> "지금: 휴대폰 안에서 인식합니다. 음성을 밖으로 보내지 않는 방식입니다. 한국어 모델이 없으면 기본 음성 인식기로 바뀌고, 말하기 창에 표시됩니다."
            SpeechRecognizer.isRecognitionAvailable(this) -> "지금: 휴대폰의 기본 음성 인식기를 씁니다. 음성이 그 인식기의 제공 업체(예: Google, 삼성)로 전송될 수 있습니다."
            else -> "음성 인식기를 찾지 못했습니다. Google 앱이나 'Google 음성 서비스'를 설치하거나 켜 주세요."
        }
    }

    private fun checkKoreanModel() {
        if (Build.VERSION.SDK_INT < 33 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) return
        supportCheck?.destroy()
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
        supportCheck = recognizer
        recognizer.checkRecognitionSupport(koreanSpeechIntent(), mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(support: RecognitionSupport) {
                Store(this@SettingsActivity).onDeviceKorean =
                    support.installedOnDeviceLanguages.any { it.startsWith("ko") }
                showSpeechInfo()
            }

            override fun onError(error: Int) = Unit // unknown: the panel tries it and falls back by itself
        })
    }

    private companion object {
        const val HOW_TO = """• 누르고 말하기: 버튼을 누른 채 짧은 진동이 오면 말하세요. 손가락을 떼지 말고 AI 앱 아이콘까지 밀어서 떼면 그 앱이 열립니다. 빈 곳에서 떼면 취소됩니다.

• 짧게 누르기: 창이 열린 채로 있습니다. 손을 떼고 말한 뒤 글을 고치고 앱 아이콘을 누르세요.

• 버튼 옮기기: 버튼에 손을 대자마자 바로 미세요. 진동이 온 뒤에 밀면 옮겨지지 않고 말하기가 됩니다.

• 클립보드: 평소에는 보내지 않습니다. 상자를 누르거나, 누른 채 상자 위에 잠깐 머물면 켜지고 꺼집니다.

• 전송은 AI 앱에서 직접 누르세요. 이 앱은 대신 누르지 않습니다."""
    }
}
