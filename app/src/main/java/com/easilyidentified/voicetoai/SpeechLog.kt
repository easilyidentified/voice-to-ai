package com.easilyidentified.voicetoai

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Order, time and length of the recogniser's callbacks in one use of the panel, to find faults that
 * only show on a real phone. It never holds spoken words. It stays on the phone until the user copies it.
 */
class SpeechLog(private val context: Context) {
    private val startedAt = SystemClock.uptimeMillis()
    private val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
    private var saved = false
    private val lines = ArrayDeque<String>()

    fun add(event: String, text: String? = null, note: String = "") {
        if (lines.size == MAX_LINES) lines.removeFirst()
        val length = if (text == null) "" else " len=${text.length}"
        lines += "+${SystemClock.uptimeMillis() - startedAt}ms $event$length $note".trimEnd()
    }

    /** Also called at each fault, so that the log is there even if the app is stopped while the panel is open. */
    fun save() {
        val store = Store(context)
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        val services = recognitionServices(context)
            .joinToString { it.packageName + if (it.isOpenTo(context)) "" else "(다른 앱에 막힘)" }
        val chosen = Settings.Secure.getString(context.contentResolver, "voice_recognition_service")
        val text = """
            |$date, 말로 AI $version, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}
            |설치된 인식기: $services
            |휴대폰 설정의 인식기: $chosen
            |앱 설정: ${store.recognizerChoice}, ${recognizerName(context, false)}, ${recognizerName(context, true)}, ko-KR: ${store.koreanSupport}
            |${lines.joinToString("\n")}
        """.trimMargin()
        store.speechLogs = (store.speechLogs.dropLast(if (saved) 1 else 0) + text).takeLast(MAX_USES)
        saved = true
    }

    private companion object {
        const val MAX_LINES = 300
        const val MAX_USES = 10
    }
}
