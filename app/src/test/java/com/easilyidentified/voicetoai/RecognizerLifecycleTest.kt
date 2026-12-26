package com.easilyidentified.voicetoai

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.IntentFilter
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.time.Duration

/** One recogniser at a time, always released, and never an endless series of restarts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi")
class RecognizerLifecycleTest {
    private inner class Fake(val onDevice: Boolean) : Recognizer {
        var listener: RecognitionListener? = null
        var released = false

        override fun start(listener: RecognitionListener) {
            assertFalse("started after release", released)
            this.listener = listener
            starts += SystemClock.uptimeMillis()
            answer(this)
        }

        override fun stop() = Unit
        override fun cancel() = Unit
        override fun release(connected: Boolean) { released = true }

        /** With the levels of a quiet room. */
        fun ready() {
            listener!!.onReadyForSpeech(Bundle())
            listener!!.onRmsChanged(-2f)
            listener!!.onRmsChanged(-1f)
        }

        fun sound(ms: Long) {
            for (t in 0..ms step 100) later(t) { listener!!.onRmsChanged(if (t % 300 == 0L) -2f else 8f) }
        }

        fun partial(text: String) = listener!!.onPartialResults(bundle(text))
        fun final(text: String) = listener!!.onResults(bundle(text))
        fun error(code: Int) = listener!!.onError(code)
        fun later(ms: Long, action: () -> Unit) = handler.postDelayed({ if (!released) action() }, ms)
    }

    private val app: Application = RuntimeEnvironment.getApplication()
    private val handler = android.os.Handler(Looper.getMainLooper())
    private val made = mutableListOf<Fake>()
    private val starts = mutableListOf<Long>()
    private var mostAlive = 0
    private var answer: (Fake) -> Unit = {}
    private val original = Recognizer.factory
    private var holding = false

    private fun alive() = made.count { !it.released }
    private fun bundle(text: String) = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Before fun setUp() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        PanelLink.panel = null
        PanelLink.holding = false
        PanelLink.cancelled = false
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val service = ComponentName("speech", "speech.Service")
        shadowOf(app.packageManager).addServiceIfNotPresent(service)
        shadowOf(app.packageManager).addIntentFilterForService(service, IntentFilter("android.speech.RecognitionService"))
        Recognizer.factory = { _, onDevice -> Fake(onDevice).also { made += it; mostAlive = maxOf(mostAlive, alive()) } }
    }

    @After fun tearDown() { Recognizer.factory = original }

    private fun dictation(transcript: Transcript = Transcript()) =
        Dictation(app, transcript, SpeechLog(app), { holding }, {}, {}, {})

    private fun assertBounded(d: Dictation, most: Int) {
        pass(300_000)
        val count = starts.size
        assertTrue("$count starts", count <= most)
        assertEquals(Dictation.Status.OFF, d.status)
        assertEquals("nothing left alive", 0, alive())
        pass(300_000)
        assertEquals(count, starts.size)
    }

    @Test fun thirtyPanelsNeverHaveTwoRecognizersAndLeaveNone() {
        repeat(30) { i ->
            val panel = Robolectric.buildActivity(PanelActivity::class.java).setup()
            pass(50)
            made.last().ready()
            made.last().partial("말 $i")
            when (i % 4) {
                0 -> panel.get().onCancel()
                1 -> { made.last().final("말 $i"); panel.get().finish() } // closed while a restart is pending
                2 -> { panel.pause().stop() } // home button or screen lock
                3 -> { panel.get().onEditStarted(); panel.get().finish() }
            }
            if (i % 4 != 2) panel.pause().stop()
            panel.destroy()
            assertEquals("after panel $i", 0, alive())
            val count = starts.size
            pass(10_000)
            assertEquals("restart after closing panel $i", count, starts.size)
        }
        assertEquals(1, mostAlive)
    }

    @Test fun sessionsThatEndEmptyAtOnceStopEvenWhileHolding() {
        holding = true
        answer = { f -> f.later(50) { f.ready(); f.later(100) { f.error(SpeechRecognizer.ERROR_NO_MATCH) } } }
        val d = dictation().apply { start() }
        assertBounded(d, 5)
        assertNotNull(d.error)
    }

    @Test fun recognizerThatNeverAnswersIsReplacedAndThenStops() {
        val d = dictation().apply { start() }
        assertBounded(d, 5)
        assertEquals(starts.size, made.size)
        assertFalse(made.last().onDevice)
        assertNotNull(d.error)
        assertEquals(1, mostAlive)
    }

    @Test fun readyWithoutAnySoundLevelIsReplacedOnceThenSwitchedAndThenStops() {
        answer = { f -> f.later(50) { f.listener!!.onReadyForSpeech(Bundle()) } }
        val d = dictation().apply { start() }
        assertBounded(d, 5)
        assertEquals(listOf(true, true, false, false, false), made.map { it.onDevice })
        assertTrue(d.error!!.contains("소리가 들어오지"))
        assertEquals(1, mostAlive)
    }

    /** Log of the owner's phone (SM-A556S, Android 16): the user spoke, and each session ended with code 7. */
    private fun ownersPhone(f: Fake) = f.later(390) {
        f.ready()
        if (!f.onDevice) return@later f.partial("말")
        f.sound(2900)
        val second = made.size > 1 || starts.size > 1
        if (second) f.later(3001) { f.listener!!.onBeginningOfSpeech() }
        f.later(3035) { f.partial(""); f.error(SpeechRecognizer.ERROR_NO_MATCH) }
    }

    @Test fun noMatchAfterSoundSwitchesToTheDefaultAtOnceAndIsRemembered() {
        holding = true
        answer = ::ownersPhone
        val transcript = Transcript()
        val d = dictation(transcript).apply { start() }
        pass(4500)
        assertEquals(listOf(true, false), made.map { it.onDevice })
        assertTrue(d.switched)
        assertEquals("말", transcript.text)
        d.destroy()
        assertFalse(dictation().onDevice)
        Store(app).recognizerChoice = RecognizerChoice.ON_DEVICE
        Store(app).recognizerChoice = RecognizerChoice.AUTO
        assertTrue("chosen again", dictation().onDevice)
        assertEquals(1, mostAlive)
    }

    @Test fun shortUseWithSoundButNoTextIsRememberedToo() {
        answer = { f -> f.later(50) { f.ready(); f.sound(2000) } }
        val d = dictation().apply { start() }
        pass(1500)
        d.finish {}
        pass(300)
        made.last().error(SpeechRecognizer.ERROR_NO_MATCH)
        assertFalse(dictation().onDevice)
        d.start() // "이어 말하기" in the same panel
        assertFalse(made.last().onDevice)
        d.destroy()
    }

    @Test fun beginningOfSpeechWithoutTextCountsAsSoundToo() {
        answer = { f -> f.later(20) { f.ready(); f.later(3000) { f.listener!!.onBeginningOfSpeech(); f.error(SpeechRecognizer.ERROR_NO_MATCH) } } }
        val d = dictation().apply { start() }
        pass(3500)
        assertFalse(d.onDevice)
        d.destroy()
    }

    @Test fun noMatchWhileTheUserIsSilentIsNoFault() {
        holding = true
        answer = { f -> f.later(50) { f.ready(); f.later(3000) { f.error(SpeechRecognizer.ERROR_NO_MATCH) } } }
        val d = dictation().apply { start() }
        pass(20_000)
        assertTrue(d.onDevice)
        assertEquals(Dictation.Status.LISTENING, d.status)
        d.destroy()
        assertTrue(dictation().onDevice)
    }

    @Test fun soundWithoutAnyCallbackIsReplacedOnceThenSwitched() {
        answer = { f -> f.later(50) { f.ready(); if (f.onDevice) f.sound(10_000) else f.partial("말") } }
        val d = dictation().apply { start() }
        pass(12_000)
        assertEquals(listOf(true, true, false), made.map { it.onDevice })
        d.destroy()
        assertFalse(dictation().onDevice)
    }

    @Test fun thinkingInSilenceIsNotCutOff() {
        answer = { f -> f.later(50) { f.ready() } }
        val d = dictation().apply { start() }
        pass(25_000)
        assertEquals(1, starts.size)
        assertEquals(Dictation.Status.LISTENING, d.status)
        d.destroy()
    }

    private fun addSpeechService(c: ComponentName, system: Boolean = true) {
        shadowOf(app.packageManager).addOrUpdateService(android.content.pm.ServiceInfo().apply {
            packageName = c.packageName
            name = c.className
            exported = true
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = c.packageName
                flags = if (system) android.content.pm.ApplicationInfo.FLAG_SYSTEM else 0
            }
        })
        shadowOf(app.packageManager).addIntentFilterForService(c, IntentFilter("android.speech.RecognitionService"))
    }

    @Test fun samsungThatRefusesGoesBackToTheDefaultAndSaysSo() {
        addSpeechService(ComponentName("com.samsung.android.bixby.agent", "com.samsung.android.bixby.agent.Service"))
        for (code in listOf(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, SpeechRecognizer.ERROR_CLIENT)) {
            Store(app).recognizerChoice = RecognizerChoice.SAMSUNG
            made.clear()
            answer = { f -> if (made.size == 1) f.error(code) else f.ready() }
            val d = dictation().apply { start() }
            pass(1000)
            assertEquals(Dictation.Status.LISTENING, d.status)
            assertEquals(RecognizerChoice.DEFAULT, Store(app).recognizerChoice)
            d.destroy()
            val settings = Robolectric.buildActivity(SettingsActivity::class.java).setup()
            val shown = texts(settings.get().window.decorView)
            assertTrue("$shown", shown.any { "오류 $code" in it } && shown.any { it.startsWith("삼성 (시험용)") })
            settings.pause().stop().destroy()
        }
    }

    @Test fun samsungThatWorksStaysAndIsNoLongerATrial() {
        addSpeechService(ComponentName("com.samsung.android.bixby.agent", "com.samsung.android.bixby.agent.Service"))
        Store(app).recognizerChoice = RecognizerChoice.SAMSUNG
        answer = { f -> f.ready(); f.partial("말") }
        dictation().apply { start(); destroy() }
        assertEquals(RecognizerChoice.SAMSUNG, Store(app).recognizerChoice)
        assertTrue(Store(app).samsungWorked)
        assertEquals("com.samsung.android.bixby.agent", defaultRecognizer(app)!!.packageName)
    }

    @Test fun tappingTheTextReleasesTheMicrophoneSoThatTheKeyboardCanDictate() {
        shadowOf(app.packageManager).installPackage(android.content.pm.PackageInfo().apply {
            packageName = "ai.app"
            applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = "ai.app"; name = "AI" }
        })
        val activity = ComponentName("ai.app", "ai.app.Share")
        shadowOf(app.packageManager).addActivityIfNotPresent(activity)
        shadowOf(app.packageManager).addIntentFilterForActivity(activity, IntentFilter("android.intent.action.SEND").apply {
            addCategory("android.intent.category.DEFAULT")
            addDataType("text/plain")
        })
        Store(app).chosenPackages = listOf("ai.app")
        answer = { f -> f.later(20) { f.ready(); f.partial("앞말") } }
        val panel = Robolectric.buildActivity(PanelActivity::class.java).setup()
        pass(50)
        val field = descendants(panel.get().window.decorView).filterIsInstance<android.widget.EditText>().single()
        assertEquals(1, alive())
        field.requestFocus()
        assertEquals("released before the keyboard listens", 0, alive())
        field.append(" 키보드로 말한 글")
        repeat(100) { pass(100) }
        assertEquals("not started again", 1, starts.size)
        panel.get().onApp(chosenApps(app).single())
        assertEquals("앞말 키보드로 말한 글", shadowOf(app).nextStartedActivity.getStringExtra("android.intent.extra.TEXT"))
        panel.pause().stop().destroy()
    }

    private fun descendants(v: View): List<View> =
        listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { descendants(g.getChildAt(it)) } } ?: emptyList())

    @Test fun defaultIsNeverAnAiApp() {
        fun add(name: String, system: Boolean) = ComponentName(name, "$name.Service").also { c ->
            addSpeechService(c, system)
        }
        val google = add("com.google.android.tts", true)
        val samsung = add("com.samsung.android.bixby.agent", true)
        val claude = add("com.anthropic.claude", false)
        val onDeviceOnly = add("com.google.android.as", true)
        fun chosen(c: ComponentName?) {
            android.provider.Settings.Secure.putString(app.contentResolver, "voice_recognition_service", c?.flattenToString())
        }
        for ((set, used) in listOf(null to google, claude to google, onDeviceOnly to google, samsung to google, google to google)) {
            chosen(set)
            assertEquals("$set", used, defaultRecognizer(app))
        }
        chosen(samsung)
        Store(app).samsungWorked = true
        assertEquals(samsung, defaultRecognizer(app))
    }

    @Test fun stuckAfterSomeWordsKeepsThemAndGoesOn() {
        val transcript = Transcript()
        answer = { f -> f.ready() }
        val d = dictation(transcript).apply { start() }
        made.last().partial("하나")
        made.last().sound(6000)
        pass(7000)
        assertEquals(2, made.size)
        made.last().partial("둘")
        assertEquals("하나 둘", transcript.text)
        d.destroy()
        assertEquals(1, mostAlive)
    }

    @Test fun longSpeechWithoutPartialResultsIsNotCutOff() {
        val transcript = Transcript()
        answer = { f -> f.ready(); f.listener!!.onBeginningOfSpeech() }
        val d = dictation(transcript).apply { start() }
        pass(25_000)
        made.single().final("긴 말")
        assertEquals("긴 말", transcript.text)
        d.destroy()
    }

    /** The real class: closing before the service answered must not destroy at once below Android 15. */
    @Config(sdk = [29])
    @Test fun recognizerClosedWhileConnectingIsParkedReusedAndThenDestroyed() {
        val first = PlatformRecognizer.obtain(app, false)
        val speech = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        first.release(connected = false)
        assertFalse(speech.isDestroyed)
        assertSame(first, PlatformRecognizer.obtain(app, false))
        pass(5000)
        assertFalse("in use again", speech.isDestroyed)
        first.release(connected = false)
        pass(1500)
        assertTrue(speech.isDestroyed)
        val next = PlatformRecognizer.obtain(app, false)
        assertTrue(next !== first)
        next.release(connected = true)
        assertTrue(shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).isDestroyed)
    }

    private fun texts(v: View): List<String> = when (v) {
        is android.widget.TextView -> listOf("${v.text}/${v.hint}")
        is android.view.ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    /** With a window, one long jump fires each timer only once, so go in small steps. */
    private fun steps(ms: Long) = repeat((ms / 50).toInt()) { pass(50) }

    @Test fun panelSaysWhenNothingWasRecognized() {
        answer = { f -> f.later(50) { f.ready(); f.later(5000) { f.error(SpeechRecognizer.ERROR_NO_MATCH) } } }
        val panel = Robolectric.buildActivity(PanelActivity::class.java).setup()
        assertTrue(texts(panel.get().window.decorView).none { "듣고 있어요" in it }) // not ready yet
        steps(5500)
        val shown = texts(panel.get().window.decorView)
        assertTrue("$shown", shown.any { it.startsWith("아직 알아들은 말이 없습니다") })
        steps(20_000)
        val stopped = texts(panel.get().window.decorView)
        assertTrue("$starts $stopped", stopped.any { it.startsWith("말을 알아듣지 못했습니다") })
        panel.pause().stop().destroy()
    }

    @Test fun chosenRecognizerIsNeverSwitched() {
        answer = { f -> f.later(20) { f.error(SpeechRecognizer.ERROR_CLIENT) } }
        for ((choice, onDevice) in listOf(RecognizerChoice.ON_DEVICE to true, RecognizerChoice.DEFAULT to false)) {
            Store(app).recognizerChoice = choice
            made.clear()
            starts.clear()
            val d = dictation().apply { start() }
            assertBounded(d, 5)
            assertNotNull(d.error)
            assertEquals(setOf(onDevice), made.map { it.onDevice }.toSet())
        }
        Store(app).recognizerChoice = RecognizerChoice.ON_DEVICE
        answer = { f -> f.later(20) { f.error(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) } }
        starts.clear()
        val d = dictation().apply { start() }
        assertBounded(d, 1)
        assertTrue(d.error!!.contains("한국어 모델"))
        assertTrue(made.last().onDevice)
    }

    @Test fun settingsStoreTheChosenRecognizer() {
        val settings = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val found = ArrayList<View>()
        settings.get().window.decorView.findViewsWithText(found, "기본 인식기", View.FIND_VIEWS_WITH_TEXT)
        found.single { it is android.widget.RadioButton }.performClick()
        assertEquals(RecognizerChoice.DEFAULT, Store(app).recognizerChoice)
        assertFalse(dictation().onDevice)
        settings.pause().stop().destroy()
    }

    @Test fun panelOffersToTryAgainAfterAFault() {
        answer = { f -> f.error(SpeechRecognizer.ERROR_SERVER) }
        val panel = Robolectric.buildActivity(PanelActivity::class.java).setup()
        steps(6000)
        val found = ArrayList<View>()
        panel.get().window.decorView.findViewsWithText(found, "다시 시도", View.FIND_VIEWS_WITH_TEXT)
        answer = { f -> f.ready() }
        val count = starts.size
        found.single { it.isClickable }.performClick()
        assertEquals(count + 1, starts.size)
        panel.pause().stop().destroy()
        assertEquals(0, alive())
    }

    @Test fun longSilenceStops() {
        for ((hold, most) in listOf(true to 12, false to 3)) {
            starts.clear()
            holding = hold
            answer = { f -> f.later(50) { f.ready(); f.later(5000) { f.error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT) } } }
            assertBounded(dictation().apply { start() }, most)
        }
    }

    @Test fun repeatedErrorsWaitLongerEachTimeWithANewRecognizerThenStop() {
        for (code in listOf(
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS, SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_SERVER,
        )) {
            Store(app).recognizerChoice = RecognizerChoice.DEFAULT
            starts.clear()
            made.clear()
            answer = { f -> f.later(20) { f.error(code) } }
            val d = dictation().apply { start() }
            assertBounded(d, 5)
            assertNotNull(d.error)
            assertTrue(starts.size >= 3)
            assertEquals("new recogniser each time", starts.size, made.size)
            val gaps = starts.zipWithNext { a, b -> b - a }
            assertEquals("code $code: $gaps", gaps.sorted().distinct(), gaps)
            // "다시 시도"
            answer = { f -> f.ready() }
            d.start()
            assertEquals(Dictation.Status.LISTENING, d.status)
            assertNull(d.error)
            d.destroy()
        }
        assertEquals(1, mostAlive)
    }

    @Test fun lateCallbacksOfAClosedSessionChangeNothing() {
        val old = dictation().apply { start() }
        val oldFake = made.last()
        val late = oldFake.listener!!
        old.destroy()
        val transcript = Transcript()
        val new = dictation(transcript).apply { start() }
        made.last().ready()
        val count = starts.size
        late.onError(SpeechRecognizer.ERROR_CLIENT)
        late.onResults(bundle("옛말"))
        late.onReadyForSpeech(Bundle())
        pass(5000)
        assertEquals(count, starts.size)
        assertEquals("", transcript.text)
        assertEquals(Dictation.Status.LISTENING, new.status)
        assertEquals(1, alive())
        new.destroy()
    }

    @Test fun lateCallbackOfAnEarlierSessionInTheSamePanelChangesNothing() {
        val d = dictation().apply { start() }
        val first = made.last().listener!!
        made.last().ready()
        made.last().final("하나")
        pass(200)
        made.last().ready()
        val count = starts.size
        first.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        pass(5000)
        assertEquals(count, starts.size)
        assertEquals(Dictation.Status.LISTENING, d.status)
        d.destroy()
    }

    @Test fun closingAndReopeningFastLeavesOneRecognizer() {
        repeat(10) {
            val d = dictation().apply { start() }
            pass(5)
            d.destroy()
        }
        val d = dictation().apply { start() }
        pass(3000)
        assertEquals(1, alive())
        assertEquals(1, mostAlive)
        d.destroy()
        assertEquals(0, alive())
    }

    @Test fun pausingToEditReleasesTheMicrophone() {
        val d = dictation().apply { start() }
        d.pause()
        assertEquals(0, alive())
        d.start()
        assertEquals(1, alive())
        d.destroy()
    }

    @Test fun onDeviceErrorIsRememberedOnceTheDefaultHearsWords() {
        answer = { f -> if (f.onDevice) f.later(20) { f.error(SpeechRecognizer.ERROR_CLIENT) } else f.later(20) { f.ready() } }
        val d = dictation().apply { start() }
        pass(2000)
        assertEquals(listOf(true, false), made.map { it.onDevice })
        assertTrue(dictation().onDevice)
        made.last().partial("말")
        d.destroy()
        assertFalse(dictation().onDevice)
        assertEquals(1, mostAlive)
    }

    @Test fun onDeviceWithoutKoreanIsRememberedAtOnce() {
        answer = { f -> if (f.onDevice) f.later(20) { f.error(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) } }
        dictation().apply { start(); pass(2000); destroy() }
        made.clear()
        dictation().apply { start(); pass(2000); destroy() }
        assertEquals(listOf(false), made.map { it.onDevice })
    }

    @Test fun onDeviceThatHearsNothingFallsBackToTheDefault() {
        holding = true
        answer = { f -> f.later(20) { f.ready(); if (f.onDevice) f.later(100) { f.error(SpeechRecognizer.ERROR_NO_MATCH) } } }
        val d = dictation().apply { start() }
        steps(6000)
        assertFalse(d.onDevice)
        assertEquals(Dictation.Status.LISTENING, d.status)
        d.destroy()
    }

    @Test fun onDeviceThatWorksIsNeverGivenUpForAnOccasionalError() {
        repeat(5) {
            answer = {}
            val d = dictation().apply { start() }
            made.last().ready()
            made.last().partial("말")
            made.last().error(SpeechRecognizer.ERROR_CLIENT)
            pass(2000)
            assertTrue(made.last().onDevice)
            d.destroy()
        }
    }

    @Test fun normalPausesRestartAtOnceWithTheSameRecognizerAndKeepAllPhrases() {
        val transcript = Transcript()
        val d = dictation(transcript).apply { start() }
        val only = made.single()
        val words = (1..15).map { "문장$it" }
        for (w in words) {
            only.ready()
            only.partial(w)
            only.final(w)
            pass(100)
        }
        assertEquals(16, starts.size)
        assertSame(only, made.single())
        assertEquals(words.joinToString(" "), transcript.text)
        d.destroy()
    }

    @Test fun logKeepsTheLastTenUsesAcrossARestartWithoutWords() {
        app.getSharedPreferences("app", 0).edit().clear().putString("speechLog", "0.2 기록").commit()
        repeat(3) { SpeechLog(app).run { add("use$it"); save() } }
        assertTrue(Store(app).speechLogs.first().contains("0.2 기록"))
        answer = { f -> f.ready(); f.partial("비밀"); f.error(SpeechRecognizer.ERROR_CLIENT) }
        repeat(12) {
            val log = SpeechLog(app)
            Dictation(app, Transcript(), log, { false }, {}, {}, {}).apply { start(); pass(100); destroy() }
            log.save()
        }
        val logs = Store(app).speechLogs
        assertEquals(10, logs.size)
        for (l in logs) {
            for (event in listOf("create on-device", "levels n=2 min=-2.0 max=-1.0", "startListening", "onError code=5", "restart", "release")) assertTrue("$event in $l", l.contains(event))
            assertFalse(l.contains("비밀"))
        }
    }

    @Test fun logIsSavedBeforeThePanelClosesInCaseTheAppIsKilled() {
        Store(app).speechLogs = emptyList()
        answer = { f -> f.ready(); f.error(SpeechRecognizer.ERROR_NO_MATCH) }
        val d = dictation().apply { start() }
        assertTrue(Store(app).speechLogs.single().contains("code=7"))
        d.destroy()
    }
}
