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
    private inner class Fake : Recognizer {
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
        Recognizer.factory = { _ -> Fake().also { made += it; mostAlive = maxOf(mostAlive, alive()) } }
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
        assertNotNull(d.error)
        assertEquals(1, mostAlive)
    }

    @Test fun readyWithoutAnySoundLevelIsReplacedAndThenStops() {
        answer = { f -> f.later(50) { f.listener!!.onReadyForSpeech(Bundle()) } }
        val d = dictation().apply { start() }
        assertBounded(d, 5)
        assertEquals(5, made.size)
        assertTrue(d.error!!.contains("소리가 들어오지"))
        assertEquals(1, mostAlive)
    }

    /** Log of a phone (SM-A556S, Android 16): the user spoke, and each session ended with code 7, without end. */
    @Test fun noMatchAlthoughTheUserSpeaksStopsEvenWhileHolding() {
        holding = true
        answer = { f ->
            f.later(390) {
                f.ready()
                f.sound(2900)
                if (starts.size > 1) f.later(3001) { f.listener!!.onBeginningOfSpeech() }
                f.later(3035) { f.partial(""); f.error(SpeechRecognizer.ERROR_NO_MATCH) }
            }
        }
        val d = dictation().apply { start() }
        assertBounded(d, 5)
        assertNotNull(d.error)
        assertEquals(1, mostAlive)
    }

    @Test fun soundWithoutAnyCallbackIsReplaced() {
        answer = { f -> f.later(50) { f.ready(); if (made.size == 1) f.sound(10_000) else f.partial("말") } }
        val transcript = Transcript()
        val d = dictation(transcript).apply { start() }
        pass(8000)
        assertEquals(2, made.size)
        assertEquals("말", transcript.text)
        d.destroy()
        assertEquals(1, mostAlive)
    }

    @Test fun noMatchWhileTheUserIsSilentIsNoFault() {
        holding = true
        answer = { f -> f.later(50) { f.ready(); f.later(3000) { f.error(SpeechRecognizer.ERROR_NO_MATCH) } } }
        val d = dictation().apply { start() }
        pass(20_000)
        assertEquals(Dictation.Status.LISTENING, d.status)
        d.destroy()
    }

    @Test fun thinkingInSilenceIsNotCutOff() {
        answer = { f -> f.later(50) { f.ready() } }
        val d = dictation().apply { start() }
        pass(25_000)
        assertEquals(1, starts.size)
        assertEquals(Dictation.Status.LISTENING, d.status)
        d.destroy()
    }

    private val samsung = ComponentName("com.samsung.android.bixby.agent", "com.samsung.android.bixby.agent.Service")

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
        addSpeechService(samsung)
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
            assertTrue("$shown", shown.any { "오류 $code" in it })
            settings.pause().stop().destroy()
        }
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
        addSpeechService(samsung)
        val claude = add("com.anthropic.claude", false)
        val onDeviceOnly = add("com.google.android.as", true)
        fun chosen(c: ComponentName?) {
            android.provider.Settings.Secure.putString(app.contentResolver, "voice_recognition_service", c?.flattenToString())
        }
        for ((set, used) in listOf(null to google, claude to google, onDeviceOnly to google, samsung to google, google to google)) {
            chosen(set)
            assertEquals("$set", used, defaultRecognizer(app))
        }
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
        val first = PlatformRecognizer.obtain(app)
        val speech = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        first.release(connected = false)
        assertFalse(speech.isDestroyed)
        assertSame(first, PlatformRecognizer.obtain(app))
        pass(5000)
        assertFalse("in use again", speech.isDestroyed)
        first.release(connected = false)
        pass(1500)
        assertTrue(speech.isDestroyed)
        val next = PlatformRecognizer.obtain(app)
        assertTrue(next !== first)
        next.release(connected = true)
        assertTrue(shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).isDestroyed)
    }

    @Test fun choicesOfVersion03BecomeDefaultOrStay() {
        addSpeechService(samsung)
        val google = ComponentName("com.google.android.tts", "com.google.android.tts.Service").also { addSpeechService(it) }
        for ((stored, choice, used) in listOf(
            Triple(null, RecognizerChoice.DEFAULT, google),
            Triple("AUTO", RecognizerChoice.DEFAULT, google),
            Triple("ON_DEVICE", RecognizerChoice.DEFAULT, google),
            Triple("DEFAULT", RecognizerChoice.DEFAULT, google),
            Triple("SAMSUNG", RecognizerChoice.SAMSUNG, samsung),
        )) {
            app.getSharedPreferences("app", 0).edit().putString("recognizer", stored)
                .putBoolean("onDeviceFailed", true).putBoolean("samsungWorked", true).commit()
            assertEquals("$stored", choice, Store(app).recognizerChoice)
            assertEquals("$stored", used, chosenRecognizer(app))
        }
    }

    private fun radios(settings: SettingsActivity) =
        descendants(settings.window.decorView).filterIsInstance<android.widget.RadioButton>()

    @Test fun settingsOfferTheChoiceOnlyWithSamsungAndSaySpeechMayLeaveThePhone() {
        for (installed in listOf(false, true)) {
            if (installed) addSpeechService(samsung)
            val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
            val settings = controller.get()
            assertEquals(if (installed) listOf("기본 인식기", "삼성") else emptyList(), radios(settings).map { it.text.toString() })
            assertEquals(1, texts(settings.window.decorView).count { "말한 내용은 인식을 위해 선택한 인식기의 제공 업체로 전송될 수 있습니다." in it })
            if (installed) {
                assertTrue(radios(settings)[0].isChecked)
                radios(settings)[1].performClick()
                assertEquals(RecognizerChoice.SAMSUNG, Store(app).recognizerChoice)
                radios(settings)[0].performClick()
                assertEquals(RecognizerChoice.DEFAULT, Store(app).recognizerChoice)
            }
            controller.pause().stop().destroy()
        }
    }

    @Test fun panelLineIsEmptyUnlessThereIsAProblem() {
        fun note(panel: PanelActivity) = org.robolectric.util.ReflectionHelpers.getField<android.widget.TextView>(
            org.robolectric.util.ReflectionHelpers.getField(panel, "view"), "note").text.toString()
        addSpeechService(samsung)
        answer = { f -> f.later(20) { f.ready(); f.partial("말") } }
        var panel = Robolectric.buildActivity(PanelActivity::class.java).setup()
        assertEquals("", note(panel.get()))
        steps(200)
        assertEquals("", note(panel.get()))
        panel.get().onListenToggle() // the user switches the microphone off
        assertEquals("", note(panel.get()))
        panel.pause().stop().destroy()

        Store(app).recognizerChoice = RecognizerChoice.SAMSUNG
        made.clear()
        answer = { f -> f.later(20) { if (made.size == 1) f.error(SpeechRecognizer.ERROR_CLIENT) else f.ready() } }
        panel = Robolectric.buildActivity(PanelActivity::class.java).setup()
        steps(500)
        assertTrue(note(panel.get()).startsWith("삼성 인식기가 거부해"))
        panel.pause().stop().destroy()
    }

    @Test fun panelSaysThatTheMicrophoneWentOffByItself() {
        answer = { f -> f.later(50) { f.ready(); if (starts.size == 1) f.partial("말"); f.later(5000) { f.error(SpeechRecognizer.ERROR_NO_MATCH) } } }
        val panel = Robolectric.buildActivity(PanelActivity::class.java).setup()
        steps(25_000)
        val shown = texts(panel.get().window.decorView)
        assertTrue("$shown", shown.any { it.startsWith("마이크 꺼짐") })
        panel.pause().stop().destroy()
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
            for (event in listOf("create ", "levels n=2 min=-2.0 max=-1.0", "startListening", "onError code=5", "restart", "release")) assertTrue("$event in $l", l.contains(event))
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
