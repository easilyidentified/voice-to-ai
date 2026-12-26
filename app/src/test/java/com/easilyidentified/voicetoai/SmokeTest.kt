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
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSpeechRecognizer
import org.robolectric.shadows.ShadowWindowManagerImpl
import java.io.ByteArrayInputStream
import java.io.File
import java.time.Duration

/** Runs the real screens and service on the JVM. The recogniser and the other apps are fakes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35])
class SmokeTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val claude = "com.anthropic.claude"

    @Before fun setUp() {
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
        Robolectric.buildActivity(PanelActivity::class.java).setup().also { idle() }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun recognizer() = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())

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
        recognizer().triggerOnReadyForSpeech(Bundle())
        recognizer().triggerOnResults(words("내일 회의"))
        idle(500)
        recognizer().triggerOnReadyForSpeech(Bundle())
        recognizer().triggerOnPartialResults(words("자료"))
        panel.choose()
        idle(300)
        assertNull("must wait for the final result", shadowOf(app).nextStartedActivity)
        recognizer().triggerOnResults(words("자료 정리해 줘"))
        idle()
        val sent = shadowOf(app).nextStartedActivity
        assertEquals(claude, sent.`package`)
        assertEquals("text/plain", sent.type)
        assertEquals("내일 회의 자료 정리해 줘", sent.getStringExtra(Intent.EXTRA_TEXT))
        assertTrue(panel.isFinishing)
    }

    @Test fun sendsLastPartialWhenFinalNeverComes() {
        val panel = openPanel().get()
        recognizer().triggerOnReadyForSpeech(Bundle())
        recognizer().triggerOnPartialResults(words("마지막 말"))
        panel.choose()
        idle(2600)
        assertEquals("마지막 말", shadowOf(app).nextStartedActivity.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test fun clipboardIsLeftOutUntilSwitchedOn() {
        setClip(ClipData.newPlainText("", "Hello"))
        val panel = openPanel().get()
        panel.onWindowFocusChanged(true)
        recognizer().triggerOnPartialResults(words("번역해 줘"))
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
        recognizer().triggerOnPartialResults(words("이 화면 설명해 줘"))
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
        recognizer().triggerOnPartialResults(words("취소할 말"))
        panel.get().onCancel()
        panel.pause().stop().destroy()
        assertNull(shadowOf(app).nextStartedActivity)
        assertEquals("취소할 말", Store(app).history.first().text)
        assertNull(PanelLink.panel)
    }

    /** The finger stays on the button's window while the panel opens, and the panel resolves its position. */
    @Test fun holdSlideAndReleaseThroughTheRealButton() {
        val service = Robolectric.buildService(ButtonService::class.java).create().startCommand(0, 1)
        val windows = app.getSystemService(WindowManager::class.java)
        val button = Shadow.extract<ShadowWindowManagerImpl>(windows).views.last()
        fun touch(action: Int, x: Float, y: Float) = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, x, y, 0)
            .also { button.dispatchTouchEvent(it) }.recycle()

        downAt = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, 5f, 5f)
        idle(250)
        assertEquals(PanelActivity::class.java.name, shadowOf(app).nextStartedActivity.component!!.className)
        val panel = openPanel().get()
        recognizer().triggerOnPartialResults(words("밀어서 보내기"))
        val icon = descendants(panel.window.decorView).first { it.contentDescription == "$claude(으)로 보내기" }
        val at = IntArray(2).also(icon::getLocationOnScreen)
        idle(500)
        touch(MotionEvent.ACTION_MOVE, at[0] + icon.width / 2f, at[1] + icon.height / 2f)
        assertTrue(icon.isPressed)
        touch(MotionEvent.ACTION_UP, at[0] + icon.width / 2f, at[1] + icon.height / 2f)
        idle(2600)
        assertEquals("밀어서 보내기", shadowOf(app).nextStartedActivity.getStringExtra(Intent.EXTRA_TEXT))
        service.destroy()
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
