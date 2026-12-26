package com.easilyidentified.voicetoai

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

fun koreanSpeechIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
    // Hints only, many recognisers ignore them. Restarting after each result is what survives pauses.
    .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000)
    .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 3000)

fun canUseOnDevice(context: Context) = Build.VERSION.SDK_INT >= 31 &&
    SpeechRecognizer.isOnDeviceRecognitionAvailable(context) && Store(context).onDeviceKorean

/** Keeps listening across pauses until it is paused or finished. Main thread only. */
class Dictation(
    private val context: Context,
    private val transcript: Transcript,
    private val log: SpeechLog,
    private val holding: () -> Boolean,
    private val onReady: () -> Unit,
    private val onLevel: (Float) -> Unit,
    private val onChange: () -> Unit,
) {
    enum class Status { STARTING, LISTENING, OFF, FINISHING }

    var status = Status.OFF
        private set
    var error: String? = null
        private set
    var onDevice = canUseOnDevice(context)
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    internal var listener: RecognitionListener? = null // for tests
        private set
    private var session = 0
    private var active = false
    private var silentRuns = 0
    private var failures = 0
    private var heardInSegment = false
    private var heardAnything = false
    private var finished: (() -> Unit)? = null

    fun start() {
        if (status != Status.OFF) return
        error = null
        silentRuns = 0
        failures = 0
        listen()
    }

    /** Stops at once and keeps what was heard so far. */
    fun pause() {
        log.add("pause")
        end()
        status = Status.OFF
        onChange()
    }

    /** Waits for the last words, but never longer than [FINAL_LIMIT_MS]. */
    fun finish(done: () -> Unit) {
        log.add("finish", transcript.text, if (active) "waiting" else "idle")
        if (!active) {
            end()
            status = Status.OFF
            done()
            return
        }
        status = Status.FINISHING
        finished = done
        handler.postDelayed({ if (status == Status.FINISHING) recognizer?.stopListening() }, TAIL_MS)
        handler.postDelayed(::complete, FINAL_LIMIT_MS)
        onChange()
    }

    fun destroy() {
        end()
        status = Status.OFF
        finished = null
        recognizer?.destroy()
        recognizer = null
    }

    private fun end() {
        handler.removeCallbacksAndMessages(null)
        transcript.commit()
        session++
        if (active) recognizer?.cancel()
        active = false
    }

    private fun complete() {
        log.add("complete", transcript.text)
        end()
        status = Status.OFF
        finished.also { finished = null }?.invoke()
    }

    private fun listen() {
        if (!SpeechRecognizer.isRecognitionAvailable(context) && !onDevice) {
            stopWith("이 휴대폰에서 음성 인식기를 찾지 못했습니다. 글을 직접 입력할 수 있습니다.")
            return
        }
        val r = recognizer ?: create().also { recognizer = it }
        status = Status.STARTING
        active = true
        r.setRecognitionListener(Listener(++session).also { listener = it })
        r.startListening(koreanSpeechIntent())
        log.add("startListening", note = if (onDevice) "on-device" else "default")
        onChange()
    }

    private fun create() =
        if (onDevice && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else SpeechRecognizer.createSpeechRecognizer(context)

    private fun recreateAndListen(delay: Long) {
        recognizer?.destroy()
        recognizer = null
        restart(delay)
    }

    private fun restart(delay: Long) {
        status = Status.STARTING
        handler.postDelayed(::listen, delay)
        onChange()
    }

    private fun stopWith(message: String?) {
        error = message
        status = Status.OFF
        onChange()
    }

    private fun segmentEnded(final: String?) {
        log.add("commit", final.orEmpty(), transcript.commit(final) + " total=${transcript.text.length}")
        active = false
        if (status == Status.FINISHING) return complete()
        if (final.isNullOrBlank() && !heardInSegment) silentRuns++ else silentRuns = 0
        // While the finger is down the user is still thinking. Hands-free, do not leave the microphone on.
        if (silentRuns >= MAX_SILENT_RUNS && !holding()) stopWith(null) else restart(RESTART_MS)
    }

    private fun failed(code: Int) {
        log.add("onError", note = "code=$code")
        if (code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
            return segmentEnded(null)
        }
        transcript.commit()
        active = false
        if (status == Status.FINISHING) return complete()
        if (code == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
            return stopWith("마이크 권한이 없습니다. 앱 설정에서 허용해 주세요.")
        }
        val busy = code == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
        if (onDevice && !busy && !heardAnything) {
            // No Korean model, or a broken on-device service. The panel shows that the default one is now in use.
            if (Build.VERSION.SDK_INT >= 33 &&
                (code == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || code == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
            ) Store(context).onDeviceKorean = false
            onDevice = false
            return recreateAndListen(0)
        }
        if (++failures <= MAX_FAILURES) return recreateAndListen(300)
        stopWith(
            when (code) {
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    "음성 인식에 인터넷 연결이 필요합니다. 연결을 확인하고 '이어 말하기'를 누르세요."
                else -> "음성 인식이 멈췄습니다(오류 $code). '이어 말하기'를 누르세요."
            }
        )
    }

    private inner class Listener(private val id: Int) : RecognitionListener {
        private fun current() = id == session && active

        init { heardInSegment = false }

        override fun onReadyForSpeech(params: Bundle?) {
            log.add("onReadyForSpeech")
            if (!current() || status != Status.STARTING) return
            status = Status.LISTENING
            onReady()
            onChange()
        }

        override fun onPartialResults(results: Bundle?) {
            if (!current()) return
            val text = results.best()
            if (text.isNullOrBlank()) return log.add("onPartialResults", "")
            heardInSegment = true
            heardAnything = true
            failures = 0
            log.add("onPartialResults", text, transcript.partial(text, SystemClock.uptimeMillis()))
            onChange()
        }

        override fun onResults(results: Bundle?) {
            if (!current()) return
            val text = results.best()
            log.add("onResults", text.orEmpty())
            if (!text.isNullOrBlank()) {
                heardAnything = true
                failures = 0
            }
            segmentEnded(text)
        }

        // Only recognisers that split a session into segments by themselves call these two.

        override fun onSegmentResults(segmentResults: Bundle) {
            if (!current()) return
            val text = segmentResults.best()
            log.add("onSegmentResults", text.orEmpty(), transcript.commit(text))
            if (!text.isNullOrBlank()) {
                heardInSegment = true
                heardAnything = true
                failures = 0
            }
            onChange()
        }

        override fun onEndOfSegmentedSession() {
            if (current()) segmentEnded(null)
        }

        override fun onError(error: Int) {
            if (current()) failed(error)
        }

        private fun Bundle?.best() = this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

        override fun onBeginningOfSpeech() = log.add("onBeginningOfSpeech")
        /** The scale is not specified. Common recognisers report about -2 to 10. */
        override fun onRmsChanged(rmsdB: Float) {
            if (current()) onLevel((rmsdB + 2) / 12)
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = log.add("onEndOfSpeech")
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private companion object {
        const val TAIL_MS = 250L
        const val FINAL_LIMIT_MS = 2500L
        const val RESTART_MS = 80L
        const val MAX_SILENT_RUNS = 3
        const val MAX_FAILURES = 3
    }
}
