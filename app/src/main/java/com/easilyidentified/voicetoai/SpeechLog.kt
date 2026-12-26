package com.easilyidentified.voicetoai

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.speech.RecognitionService

/**
 * Order, time and length of the recogniser's callbacks in one use of the panel, to find faults that
 * only show on a real phone. It never holds spoken words. It stays on the phone until the user copies it.
 */
class SpeechLog(private val context: Context) {
    private val startedAt = SystemClock.uptimeMillis()
    private val lines = ArrayDeque<String>()

    fun add(event: String, text: String? = null, note: String = "") {
        if (lines.size == MAX_LINES) lines.removeFirst()
        val length = if (text == null) "" else " len=${text.length}"
        lines += "+${SystemClock.uptimeMillis() - startedAt}ms $event$length $note".trimEnd()
    }

    fun save() {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        val services = context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .joinToString { it.serviceInfo.packageName }
        Store(context).speechLog = """
            |말로 AI $version, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}
            |설치된 인식기: $services
            |${lines.joinToString("\n")}
        """.trimMargin()
    }

    private companion object {
        const val MAX_LINES = 500
    }
}
