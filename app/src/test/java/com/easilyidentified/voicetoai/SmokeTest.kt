package com.easilyidentified.voicetoai

import android.Manifest
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.speech.SpeechRecognizer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.core.content.FileProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.util.ReflectionHelpers
import java.io.ByteArrayInputStream
import java.io.File
import java.time.Duration

/** Runs the real screens and service on the JVM. The recogniser and the other apps are fakes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], qualifiers = "w411dp-h891dp-420dpi")
class SmokeTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val claude = "com.anthropic.claude"

    @Before fun setUp() {
        // Frames follow the test clock. Otherwise the endless drift of the icons keeps the looper busy for ever.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        PanelLink.panel = null
        PanelLink.holding = false
        PanelLink.cancelled = false
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowSettings.setCanDrawOverlays(true)
        install(claude, "text/plain", "image/*")
        val pm = shadowOf(app.packageManager)
        val service = ComponentName("speech", "speech.Service")
        pm.addServiceIfNotPresent(service)
        pm.addIntentFilterForService(service, IntentFilter("android.speech.RecognitionService"))
    }

    private fun install(name: String, vararg types: String) {
        val component = ComponentName(name, "$name.Share")
        val pm = shadowOf(app.packageManager)
        val info = ApplicationInfo().also { it.packageName = name; it.nonLocalizedLabel = name }
        val share = ActivityInfo().also {
            it.packageName = name
            it.name = component.className
            it.exported = true
            it.applicationInfo = info
        }
        pm.addOrUpdateActivity(share)
        for (type in types) {
            pm.addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_SEND).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataType(type)
            })
        }
    }

    private fun openPanel(): ActivityController<PanelActivity> =
        Robolectric.buildActivity(PanelActivity::class.java).setup().also { idle(50) }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** What the running recogniser would call. */
    private fun recognizer() = ReflectionHelpers.getField<Dictation>(PanelLink.panel, "dictation").listener!!

    private fun words(text: String) =
        Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }

    private fun setClip(clip: ClipData) =
        (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)

    private fun PanelActivity.choose() = onApp(chosenApps(this).single())

    @Test fun settingsAndHistoryOpen() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup()
        Store(app).history = listOf(HistoryEntry(1, "말"))
        Robolectric.buildActivity(HistoryActivity::class.java).setup()
        assertEquals(listOf(claude), chosenApps(app).map { it.packageName })
    }

    @Test fun buttonServiceShowsButtonAndCopyOffer() {
        val service = Robolectric.buildService(ButtonService::class.java).create().startCommand(0, 1)
        service.get().offerCopy("말")
        service.destroy()
        assertNull(ButtonService.instance)
    }

    @Test fun joinsPausesWaitsForLastWordsAndSends() {
        val panel = openPanel().get()
        recognizer().onReadyForSpeech(Bundle())
        recognizer().onResults(words("내일 회의"))
        idle(500)
        recognizer().onReadyForSpeech(Bundle())
        recognizer().onPartialResults(words("자료"))
        panel.choose()
        idle(300)
        assertNull("must wait for the final result", shadowOf(app).nextStartedActivity)
        recognizer().onResults(words("자료 정리해 줘"))
        idle()
        val sent = shadowOf(app).nextStartedActivity
        assertEquals(claude, sent.`package`)
        assertEquals("text/plain", sent.type)
        assertEquals("내일 회의 자료 정리해 줘", sent.getStringExtra(Intent.EXTRA_TEXT))
        assertTrue(panel.isFinishing)
    }

    @Test fun sendsLastPartialWhenFinalNeverComes() {
        val panel = openPanel().get()
        recognizer().onReadyForSpeech(Bundle())
        recognizer().onPartialResults(words("마지막 말"))
        panel.choose()
        idle(2600)
        assertEquals("마지막 말", shadowOf(app).nextStartedActivity.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test fun clipboardIsLeftOutUntilSwitchedOn() {
        setClip(ClipData.newPlainText("", "Hello"))
        val panel = openPanel().get()
        panel.onWindowFocusChanged(true)
        recognizer().onPartialResults(words("번역해 줘"))
        panel.onClipboard()
        panel.choose()
        idle(2600)
        assertEquals("번역해 줘\n\n[클립보드 내용]\nHello", shadowOf(app).nextStartedActivity.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Config(shadows = [FileProviderOnWindows::class], instrumentedPackages = ["androidx.core.content"])
    @Test fun imageIsCopiedAndSharedWithTheSpeech() {
        val source = Uri.parse("content://shots/1")
        shadowOf(app.contentResolver).registerInputStream(source, ByteArrayInputStream(byteArrayOf(1, 2, 3)))
        setClip(ClipData("", arrayOf("image/png"), ClipData.Item(source)))
        val panel = openPanel().get()
        panel.onWindowFocusChanged(true)
        recognizer().onPartialResults(words("이 화면 설명해 줘"))
        panel.onClipboard()
        panel.choose()
        idle(2600)
        for (i in 1..50) { if (panel.isFinishing) break; Thread.sleep(20); idle() }
        val sent = shadowOf(app).nextStartedActivity
        assertNotNull(sent)
        assertEquals("image/png", sent.type)
        assertEquals("이 화면 설명해 줘", sent.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals("${app.packageName}.files", sent.clipData!!.getItemAt(0).uri.authority)
        assertTrue(sent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test fun nothingToSendKeepsPanelOpen() {
        val panel = openPanel().get()
        panel.choose()
        idle(2600)
        assertNull(shadowOf(app).nextStartedActivity)
        assertFalse(panel.isFinishing)
    }

    @Test fun cancelStoresSpeechButSendsNothing() {
        val panel = openPanel()
        recognizer().onPartialResults(words("취소할 말"))
        panel.get().onCancel()
        panel.pause().stop().destroy()
        assertNull(shadowOf(app).nextStartedActivity)
        assertEquals("취소할 말", Store(app).history.first().text)
        assertNull(PanelLink.panel)
    }

    private fun density() = app.resources.displayMetrics.density

    /** Presses the real line on the edge. [toX] and [toY] are dp from the button centre. */
    private inner class Finger {
        val service: ServiceController<ButtonService> =
            Robolectric.buildService(ButtonService::class.java).create().startCommand(0, 1)
        private val line = Shadow.extract<ShadowWindowManagerImpl>(app.getSystemService(WindowManager::class.java)).views.last()
        private val screen = app.resources.displayMetrics.widthPixels

        fun touch(action: Int, toX: Float, toY: Float) {
            val x = if (PanelLink.onLeft) Fan.HUB_INSET * density() + toX * density() else screen - Fan.HUB_INSET * density() + toX * density()
            if (action == MotionEvent.ACTION_DOWN) downAt = SystemClock.uptimeMillis()
            val e = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, x, PanelLink.centerY + toY * density(), 0)
            line.dispatchTouchEvent(e)
            e.recycle()
        }

        fun press(): PanelActivity {
            touch(MotionEvent.ACTION_DOWN, 20f, 0f)
            assertEquals(PanelActivity::class.java.name, shadowOf(app).nextStartedActivity.component!!.className)
            return openPanel().get()
        }
    }

    @Test fun pointingHalfwayAndReleasingSends() {
        for (onLeft in listOf(false, true)) {
            Store(app).buttonOnLeft = onLeft
            val finger = Finger()
            finger.press()
            recognizer().onPartialResults(words("밀어서 보내기"))
            idle(500)
            finger.touch(MotionEvent.ACTION_MOVE, if (onLeft) 55f else -55f, 0f)
            finger.touch(MotionEvent.ACTION_UP, if (onLeft) 55f else -55f, 0f)
            idle(2600)
            assertEquals("밀어서 보내기", shadowOf(app).nextStartedActivity.getStringExtra(Intent.EXTRA_TEXT))
            PanelLink.panel = null
            finger.service.destroy()
        }
    }

    @Test fun returningToTheButtonCancels() {
        val finger = Finger()
        val panel = finger.press()
        finger.touch(MotionEvent.ACTION_MOVE, -60f, 0f)
        finger.touch(MotionEvent.ACTION_MOVE, 0f, 0f)
        idle(500)
        finger.touch(MotionEvent.ACTION_UP, 0f, 0f)
        assertTrue(panel.isFinishing)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun passingOverTheClipboardDotSwitchesItOncePerEntry() {
        setClip(ClipData.newPlainText("", "Hello"))
        val finger = Finger()
        val panel = finger.press()
        panel.onWindowFocusChanged(true)
        recognizer().onPartialResults(words("번역해 줘"))
        finger.touch(MotionEvent.ACTION_MOVE, Fan.CLIP_X, Fan.clipY(1))
        finger.touch(MotionEvent.ACTION_MOVE, Fan.CLIP_X + 5, Fan.clipY(1))
        finger.touch(MotionEvent.ACTION_MOVE, -60f, 0f)
        finger.touch(MotionEvent.ACTION_UP, -60f, 0f)
        idle(2600)
        assertEquals("번역해 줘\n\n[클립보드 내용]\nHello", shadowOf(app).nextStartedActivity.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test fun touchTakenByBackGestureMovesTheLineInAndKeepsThePanel() {
        val finger = Finger()
        val panel = finger.press()
        finger.touch(MotionEvent.ACTION_CANCEL, -10f, 0f)
        assertTrue(Store(app).lineInset)
        assertFalse(panel.isFinishing)
        assertFalse(PanelLink.holding)
    }

    @Test fun draggingTheButtonInTheOpenPanelMovesTheLine() {
        val finger = Finger()
        val panel = finger.press()
        finger.touch(MotionEvent.ACTION_UP, 20f, 0f)
        idle(600)
        val hub = descendants(panel.window.decorView).first { it.contentDescription?.startsWith("닫기") == true }
        fun drag(action: Int, x: Float, y: Float) = MotionEvent.obtain(0, SystemClock.uptimeMillis(), action, x, y, 0).let(hub::dispatchTouchEvent)
        drag(MotionEvent.ACTION_DOWN, 1000f, PanelLink.centerY)
        drag(MotionEvent.ACTION_MOVE, 60f, 450 * density())
        drag(MotionEvent.ACTION_UP, 60f, 450 * density())
        assertTrue(Store(app).buttonOnLeft)
        assertEquals(450 * density(), PanelLink.centerY, 2f)
        assertFalse(panel.isFinishing)
    }

    @Test fun iconsAndActionsAreLabelledAndLargeEnough() {
        setClip(ClipData.newPlainText("", "Hello"))
        val panel = openPanel().get()
        panel.onWindowFocusChanged(true)
        recognizer().onPartialResults(words("말"))
        idle(1500)
        val targets = descendants(panel.window.decorView).filter { it.hasOnClickListeners() && it.visibility == View.VISIBLE }
        assertTrue(targets.size >= 5)
        for (t in targets) {
            val name = t.contentDescription ?: (t as? TextView)?.text
            assertFalse("no label: $t", name.isNullOrBlank())
            assertTrue("$name is ${t.width}x${t.height}", minOf(t.width, t.height) >= (48 * density()).toInt())
        }
    }

    private var downAt = 0L

    private fun descendants(view: View): List<View> =
        listOf(view) + ((view as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { descendants(g.getChildAt(it)) } } ?: emptyList())
}

/** FileProvider compares paths with '/', so its lookup cannot work on a Windows JVM. */
@Implements(FileProvider::class)
object FileProviderOnWindows {
    @JvmStatic
    @Implementation
    fun getUriForFile(context: Context, authority: String, file: File): Uri {
        check(file.parentFile == File(context.cacheDir, "shared") && file.length() == 3L)
        return Uri.parse("content://$authority/shared/${file.name}")
    }
}
