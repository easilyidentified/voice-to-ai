package com.easilyidentified.voicetoai

import android.app.Application
import android.content.ComponentName
import android.content.IntentFilter
import android.os.Bundle
import android.os.Looper
import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.time.Duration

/** Replays the callback orders of real recognisers. Every phrase must stay, once and in order. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DictationTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val transcript = Transcript()
    private val log by lazy { SpeechLog(app) }
    private lateinit var dictation: Dictation

    @Before fun start() {
        val service = ComponentName("speech", "speech.Service")
        shadowOf(app.packageManager).addServiceIfNotPresent(service)
        shadowOf(app.packageManager).addIntentFilterForService(service, IntentFilter("android.speech.RecognitionService"))
        dictation = Dictation(app, transcript, log, holding = { true }, onReady = {}, onLevel = {}, onChange = {})
        dictation.start()
        pass(10)
        ready()
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun recognizer() = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
    private fun bundle(text: String) = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }
    private fun ready() = recognizer().triggerOnReadyForSpeech(Bundle())
    private fun final(text: String) = recognizer().triggerOnResults(bundle(text))

    private fun partials(vararg texts: String) = texts.forEach {
        pass(250)
        recognizer().triggerOnPartialResults(bundle(it))
    }

    @Test fun partialsThatStartOverAfterAPauseKeepTheEarlierPhrase() {
        partials("내일", "내일 회의", "내일 회의 자료를")
        pass(2000)
        partials("표로", "표로 정리해", "표로 정리해 줘")
        assertEquals("내일 회의 자료를 표로 정리해 줘", transcript.text)
        final("표로 정리해 줘")
        assertEquals("내일 회의 자료를 표로 정리해 줘", transcript.text)
    }

    @Test fun partialsThatStartOverWithoutANoticeablePauseKeepTheEarlierPhrase() {
        partials("내일 회의", "내일 회의 자료를", "표로", "표로 정리해 줘")
        assertEquals("내일 회의 자료를 표로 정리해 줘", transcript.text)
    }

    @Test fun finalWithOnlyTheLastPhraseKeepsTheOthers() {
        partials("내일 회의 자료를", "내일 회의 자료를 표로 정리해 줘")
        final("표로 정리해 줘")
        assertEquals("내일 회의 자료를 표로 정리해 줘", transcript.text)
    }

    @Test fun finalForAPhraseThatNeverHadAPartialIsAdded() {
        partials("내일 회의 자료를")
        pass(2000)
        final("표로 정리해 줘")
        assertEquals("내일 회의 자료를 표로 정리해 줘", transcript.text)
    }

    @Test fun finalWithTheWholeSessionIsNotAddedAgain() {
        partials("내일 회의 자료를")
        pass(2000)
        partials("표로", "표로 정리해 줘")
        final("내일 회의 자료를 표로 정리해 줘.")
        assertEquals("내일 회의 자료를 표로 정리해 줘.", transcript.text)
    }

    @Test fun errorsAfterPartialsKeepTheWords() {
        for (code in listOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_CLIENT)) {
            transcript.replace("")
            partials("내일 회의 자료를")
            recognizer().triggerOnError(code)
            pass(500)
            ready()
            partials("표로", "표로 정리해 줘")
            assertEquals("after error $code", "내일 회의 자료를 표로 정리해 줘", transcript.text)
        }
    }

    @Test fun segmentedSession() {
        partials("내일 회의", "내일 회의 자료를")
        dictation.listener!!.onSegmentResults(bundle("내일 회의 자료를"))
        partials("표로", "표로 정리해")
        dictation.listener!!.onSegmentResults(bundle("표로 정리해 줘"))
        dictation.listener!!.onEndOfSegmentedSession()
        pass(500)
        ready()
        partials("영어로도")
        assertEquals("내일 회의 자료를 표로 정리해 줘 영어로도", transcript.text)
    }

    @Test fun revisionsReplaceThePhrase() {
        partials("네", "네일", "네일 회의", "내일 회의", "내일 회의 자료", "내일 회의록 자료를 정리")
        final("내일 회의록 자료를 정리해.")
        assertEquals("내일 회의록 자료를 정리해.", transcript.text)
    }

    @Test fun firstGuessThatChangesCompletelyIsReplaced() {
        partials("어", "오늘", "오늘 회의")
        assertEquals("오늘 회의", transcript.text)
        transcript.replace("")
        partials("그 래서", "크래시 로그 좀") // one breath, whole guess rewritten
        assertEquals("크래시 로그 좀", transcript.text)
    }

    @Test fun extensionAfterAPauseIsNotDuplicated() {
        partials("내일 회의")
        pass(3000)
        partials("내일 회의 자료를", "내일 회의 자료를 정리해")
        assertEquals("내일 회의 자료를 정리해", transcript.text)
    }

    @Test fun briefShrinkIsNotDuplicated() {
        partials("내일 회의 자료를 정리해", "내일", "내일 회의 자료를 정리해 줘")
        assertEquals("내일 회의 자료를 정리해 줘", transcript.text)
    }

    @Test fun numbersWrittenAsDigitsInTheFinalAreNotDuplicated() {
        partials("이천이십육 년 십이 월", "이천이십육 년 십이 월 이십칠 일")
        pass(1500)
        final("2026년 12월 27일")
        assertEquals("2026년 12월 27일", transcript.text)
    }

    @Test fun similarEndingsAreStillTwoPhrases() {
        partials("파일 정리해 줘")
        pass(1500)
        partials("번역해 줘")
        assertEquals("파일 정리해 줘 번역해 줘", transcript.text)
    }

    @Test fun editedTextStaysWhenSpeechContinues() {
        partials("네일 회의")
        dictation.pause()
        transcript.replace("모레 회의,")
        dictation.start()
        pass(10)
        ready()
        partials("자료를", "자료를 모아")
        pass(2000)
        partials("표로", "표로 정리")
        final("표로 정리")
        assertEquals("모레 회의, 자료를 모아 표로 정리", transcript.text)
    }

    @Test fun logHasOrderAndLengthsButNoWords() {
        partials("내일 회의 자료를")
        pass(2000)
        partials("표로")
        recognizer().triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
        log.save()
        val text = Store(app).speechLogs.last()
        assertTrue(text, Regex("startListening on-device[\\s\\S]*onReadyForSpeech[\\s\\S]*onPartialResults len=9 first[\\s\\S]*onPartialResults len=2 new-phrase[\\s\\S]*onError code=7").containsMatchIn(text))
        assertTrue(text, text.contains("API 35"))
        for (word in listOf("내일", "회의", "자료", "표로")) assertFalse(text.contains(word))
    }

    @Test fun finishKeepsEveryPhrase() {
        partials("내일 회의 자료를")
        pass(2000)
        partials("표로")
        var sent = ""
        dictation.finish { sent = transcript.text }
        pass(300)
        final("표로 정리해 줘")
        assertEquals("내일 회의 자료를 표로 정리해 줘", sent)
    }
}
