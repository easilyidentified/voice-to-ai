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

fun hasOnDevice(context: Context) = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

fun usesOnDevice(context: Context) = Store(context).run {
    when (recognizerChoice) {
        RecognizerChoice.AUTO -> hasOnDevice(context) && onDeviceKorean && !onDeviceFailed
        RecognizerChoice.ON_DEVICE -> hasOnDevice(context)
        RecognizerChoice.DEFAULT, RecognizerChoice.SAMSUNG -> false
    }
}

/**
 * Keeps listening across pauses until it is paused or finished. Main thread only.
 * At most one recogniser exists at a time. It is released whenever listening stops.
 */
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
    var onDevice = usesOnDevice(context)
        private set
    private var choice = Store(context).recognizerChoice
    /** This use of the panel began with another one and went over to the default recogniser. */
    var switched = false
        private set
    private val mayFallBack get() = onDevice && choice == RecognizerChoice.AUTO

    /** The last session gave nothing and another one follows. The panel says so. */
    val hearsNothing get() = status != Status.OFF && silentRuns + failures > 0

    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { timedOut() }
    private val audioCheck = Runnable { if (active && !speechReported && levels.flat) stuck(NO_AUDIO) }
    private var recognizer: Recognizer? = null
    private var createdAt = 0L
    private var answered = false
    internal var listener: RecognitionListener? = null // for tests
        private set
    private var session = 0
    private var active = false
    private var silentRuns = 0
    private var failures = 0
    private var sessionAt = 0L
    private var heardInSegment = false
    private var speechReported = false
    private var levels = Levels()
    private var heardAnything = false
    /** The on-device recogniser gave up for an unclear reason. Words from the default one prove that it was at fault. */
    private var suspectOnDevice = false
    private var finished: (() -> Unit)? = null

    fun start() {
        if (status != Status.OFF) return
        error = null
        silentRuns = 0
        failures = 0
        heardAnything = false
        if (mayFallBack && Store(context).onDeviceFailed) useDefaultRecognizer()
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
        handler.postDelayed({ if (status == Status.FINISHING) recognizer?.stop() }, TAIL_MS)
        handler.postDelayed(::complete, FINAL_LIMIT_MS)
        onChange()
    }

    fun destroy() {
        end()
        status = Status.OFF
        finished = null
    }

    private fun end() {
        handler.removeCallbacksAndMessages(null)
        transcript.commit()
        session++
        if (active) {
            recognizer?.cancel()
            sessionOver()
        }
        release()
    }

    private fun complete() {
        log.add("complete", transcript.text)
        if (active) noteDeafness()
        end()
        status = Status.OFF
        finished.also { finished = null }?.invoke()
    }

    private fun listen() {
        if (choice == RecognizerChoice.ON_DEVICE && !onDevice) {
            stopWith("이 휴대폰에서는 '휴대폰 안' 인식을 쓸 수 없습니다. 앱의 '4. 음성 인식'에서 '자동'을 고르세요.")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context) && !onDevice) {
            stopWith("이 휴대폰에서 음성 인식기를 찾지 못했습니다. 글을 직접 입력할 수 있습니다.")
            return
        }
        val r = recognizer ?: create()
        status = Status.STARTING
        active = true
        sessionAt = SystemClock.uptimeMillis()
        speechReported = false
        levels = Levels()
        log.add("startListening", note = if (onDevice) "on-device" else "default")
        expectAnswer(READY_LIMIT_MS)
        val l = Listener(++session).also { listener = it }
        try {
            r.start(l)
        } catch (_: SecurityException) { // Android 11 and older throw when a service refuses other apps
            l.onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
        }
        onChange()
    }

    private fun create(): Recognizer {
        log.add("create", note = recognizerName(context, onDevice))
        createdAt = SystemClock.uptimeMillis()
        answered = false
        return Recognizer.factory(context, onDevice).also { recognizer = it }
    }

    private fun release() {
        val r = recognizer ?: return
        recognizer = null
        log.add("release")
        r.release(connected = answered || SystemClock.uptimeMillis() - createdAt >= CONNECT_MS)
    }

    private fun restart(delay: Long) {
        log.add("restart", note = "in ${delay}ms")
        status = Status.STARTING
        handler.postDelayed(::listen, delay)
        onChange()
    }

    /** Some recognisers go quiet without any error, so every wait for a callback has an end. */
    private fun expectAnswer(ms: Long) {
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, ms)
    }

    private fun timedOut() {
        if (!active) return
        log.add("timeout")
        recognizer?.cancel()
        if (status == Status.STARTING) return failed(NO_ANSWER)
        release()
        segmentEnded(null)
    }

    /** There is sound but no word, or no sound at all, and the recogniser does not report it as an error. */
    private fun stuck(code: Int) {
        log.add("stuck", note = "code=$code")
        noteDeafness()
        recognizer?.cancel()
        if (!heardInSegment) return failed(code)
        release()
        segmentEnded(null)
    }

    private val soundHeard get() = speechReported || levels.loudMs >= SOUND_MS

    /** Remembered at once, so that a panel closed early is enough. Words from the same recogniser take it back. */
    private fun noteDeafness() {
        if (onDevice && !heardAnything && soundHeard) Store(context).onDeviceFailed = true
    }

    private fun sessionOver() {
        active = false
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(audioCheck)
        log.add("levels", note = levels.toString())
    }

    private fun useDefaultRecognizer() {
        log.add("fallback to default")
        onDevice = false
        switched = true
    }

    private fun heard() {
        failures = 0
        silentRuns = 0
        if (heardAnything) return
        heardAnything = true
        val store = Store(context)
        if (choice == RecognizerChoice.SAMSUNG) store.samsungWorked = true
        if (onDevice) store.onDeviceFailed = false else if (suspectOnDevice) store.onDeviceFailed = true
        suspectOnDevice = false
    }

    private fun stopWith(message: String?) {
        release()
        log.save()
        error = message
        status = Status.OFF
        onChange()
    }

    private fun segmentEnded(final: String?) {
        log.add("commit", final.orEmpty(), transcript.commit(final) + " total=${transcript.text.length}")
        if (final.isNullOrBlank()) noteDeafness()
        sessionOver()
        if (status == Status.FINISHING) return complete()
        if (!final.isNullOrBlank() || heardInSegment) return restart(RESTART_MS)

        log.save()
        if (soundHeard) return failed(NO_TEXT)
        if (SystemClock.uptimeMillis() - sessionAt < REAL_SILENCE_MS) return failed(TOO_SHORT)
        release()
        silentRuns++
        // While the finger is down the user may still be thinking. Hands-free, do not leave the microphone on.
        if (silentRuns >= if (holding()) MAX_SILENT_RUNS_HOLDING else MAX_SILENT_RUNS) {
            return stopWith(if (heardAnything) null else NOTHING_HEARD)
        }
        restart(RESTART_MS)
    }

    private fun failed(code: Int) {
        if (code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
            return segmentEnded(null)
        }
        transcript.commit()
        if (active) sessionOver()
        if (status == Status.FINISHING) return complete()
        release()
        log.save()
        if (choice == RecognizerChoice.SAMSUNG && !heardAnything &&
            (code == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS || code == SpeechRecognizer.ERROR_CLIENT)
        ) {
            choice = RecognizerChoice.DEFAULT
            Store(context).run { recognizerChoice = choice; samsungRefused = code }
            useDefaultRecognizer()
            return restart(RESTART_MS)
        }
        if (code == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
            return stopWith("마이크 권한이 없습니다. 앱 설정에서 허용해 주세요.")
        }
        failures++
        val noKorean = Build.VERSION.SDK_INT >= 33 &&
            (code == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || code == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        val deaf = code == NO_TEXT || code == STUCK
        val mayRecover = code == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || code in listOf(NO_ANSWER, TOO_SHORT, STUCK, NO_AUDIO)
        if (mayFallBack && (failures >= 2 || !mayRecover && !heardAnything)) {
            // No Korean model, or a broken on-device service. The panel shows that the default one is now in use.
            if (noKorean) Store(context).onDeviceKorean = false
            suspectOnDevice = !heardAnything
            useDefaultRecognizer()
            return restart(RESTART_MS)
        }
        if (noKorean && onDevice) return stopWith("휴대폰 안에 한국어 모델이 없습니다. 앱의 '4. 음성 인식'에서 '자동'을 고르세요.")
        if (failures <= MAX_FAILURES) return restart(if (deaf) RESTART_MS else FIRST_RETRY_MS shl (failures - 1))
        stopWith(
            when (code) {
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    "음성 인식에 인터넷 연결이 필요합니다. 연결을 확인하고 '다시 시도'를 누르세요."
                NO_ANSWER -> "음성 인식기가 응답하지 않습니다. '다시 시도'를 누르세요."
                NO_AUDIO -> "음성 인식기에 소리가 들어오지 않습니다. '다시 시도'를 누르세요."
                NO_TEXT, STUCK, TOO_SHORT ->
                    if (onDevice) "$NOTHING_HEARD 앱의 '4. 음성 인식'에서 다른 인식기도 고를 수 있습니다." else NOTHING_HEARD
                else -> "음성 인식이 멈췄습니다(오류 $code). '다시 시도'를 누르세요."
            }
        )
    }

    private inner class Listener(private val id: Int) : RecognitionListener {
        private fun current() = id == session && active

        private fun speechCallback() {
            speechReported = true
            levels.loudAtSpeech = levels.loudMs
            expectAnswer(QUIET_LIMIT_MS)
        }

        init { heardInSegment = false }

        override fun onReadyForSpeech(params: Bundle?) {
            if (!current()) return log.add("onReadyForSpeech", note = "stale")
            log.add("onReadyForSpeech")
            answered = true
            expectAnswer(QUIET_LIMIT_MS)
            handler.postDelayed(audioCheck, AUDIO_LIMIT_MS)
            if (status != Status.STARTING) return
            status = Status.LISTENING
            onReady()
            onChange()
        }

        override fun onPartialResults(results: Bundle?) {
            if (!current()) return
            val text = results.best()
            if (text.isNullOrBlank()) return log.add("onPartialResults", "")
            heardInSegment = true
            heard()
            speechCallback()
            log.add("onPartialResults", text, transcript.partial(text, SystemClock.uptimeMillis()))
            onChange()
        }

        override fun onResults(results: Bundle?) {
            if (!current()) return
            val text = results.best()
            log.add("onResults", text.orEmpty())
            if (!text.isNullOrBlank()) heard()
            segmentEnded(text)
        }

        // Only recognisers that split a session into segments by themselves call these two.

        override fun onSegmentResults(segmentResults: Bundle) {
            if (!current()) return
            val text = segmentResults.best()
            log.add("onSegmentResults", text.orEmpty(), transcript.commit(text))
            if (!text.isNullOrBlank()) {
                heardInSegment = true
                heard()
            }
            speechCallback()
            onChange()
        }

        override fun onEndOfSegmentedSession() {
            if (current()) segmentEnded(null)
        }

        override fun onError(error: Int) {
            if (!current()) return log.add("onError", note = "code=$error stale")
            log.add("onError", note = "code=$error")
            answered = true
            failed(error)
        }

        private fun Bundle?.best() = this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

        override fun onBeginningOfSpeech() {
            log.add("onBeginningOfSpeech")
            if (!current()) return
            speechCallback()
            expectAnswer(LONG_SPEECH_LIMIT_MS) // not every recogniser sends partial results
        }

        /** The scale is not specified. Common recognisers report about -2 to 10. */
        override fun onRmsChanged(rmsdB: Float) {
            if (!current()) return
            onLevel((rmsdB + 2) / 12)
            levels.add(rmsdB)
            if (status == Status.FINISHING) return
            val loud = levels.loudMs - levels.loudAtSpeech
            if (!speechReported && loud >= STUCK_MS || heardInSegment && loud >= STUCK_AFTER_WORDS_MS) stuck(STUCK)
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() {
            log.add("onEndOfSpeech")
            if (current()) expectAnswer(READY_LIMIT_MS)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private companion object {
        const val TAIL_MS = 250L
        const val FINAL_LIMIT_MS = 2500L
        const val RESTART_MS = 80L
        const val MAX_SILENT_RUNS = 3
        const val MAX_SILENT_RUNS_HOLDING = 10
        const val MAX_FAILURES = 4
        const val FIRST_RETRY_MS = 300L
        /** An empty session shorter than this is a fault. A real silence takes the recogniser several seconds. */
        const val REAL_SILENCE_MS = 1500L
        const val READY_LIMIT_MS = 5000L
        const val AUDIO_LIMIT_MS = 4000L
        const val QUIET_LIMIT_MS = 30_000L
        const val LONG_SPEECH_LIMIT_MS = 60_000L
        /** This much sound in a session means that the user spoke. */
        const val SOUND_MS = 500L
        const val STUCK_MS = 3000L
        const val STUCK_AFTER_WORDS_MS = 4000L
        // Own codes next to those of SpeechRecognizer, which are positive.
        const val NO_ANSWER = -1
        const val TOO_SHORT = -2
        const val NO_TEXT = -3
        const val STUCK = -4
        const val NO_AUDIO = -5
        const val NOTHING_HEARD = "말을 알아듣지 못했습니다. '다시 시도'를 누르고 말해 주세요."
    }
}

/** Sound level of one session, to tell a silent user from a recogniser that does not understand. */
private class Levels {
    private var count = 0
    private var min = Float.MAX_VALUE
    private var max = -Float.MAX_VALUE
    private var lastAt = 0L
    var loudMs = 0L
        private set
    var loudAtSpeech = 0L

    /** No level at all, or always the same one: the recogniser gets no audio. */
    val flat get() = max <= min

    fun add(level: Float) {
        val now = SystemClock.uptimeMillis()
        count++
        min = minOf(min, level)
        max = maxOf(max, level)
        // Relative to the quietest moment, because the scale is not specified.
        if (count > 1 && level >= min + LOUD_STEP) loudMs += minOf(now - lastAt, 200)
        lastAt = now
    }

    override fun toString() = if (count == 0) "n=0" else "n=$count min=$min max=$max loud=${loudMs}ms"

    private companion object {
        const val LOUD_STEP = 3f
    }
}
