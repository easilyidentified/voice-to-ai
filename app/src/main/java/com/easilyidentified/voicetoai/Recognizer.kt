package com.easilyidentified.voicetoai

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/** SAMSUNG goes back to DEFAULT when it refuses us. */
enum class RecognizerChoice(val label: String) { DEFAULT("기본 인식기"), SAMSUNG("삼성") }

private const val GOOGLE_SPEECH = "com.google.android.tts"
private const val ON_DEVICE_ONLY = "com.google.android.as"
private const val SAMSUNG = "com.samsung.android.bixby.agent"

fun recognitionServices(context: Context): List<ServiceInfo> =
    context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0).map { it.serviceInfo }

fun ServiceInfo.isOpenTo(context: Context) =
    exported && (permission == null || context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED)

private val ServiceInfo.component get() = ComponentName(packageName, name)

fun samsungRecognizer(context: Context) =
    recognitionServices(context).find { it.packageName == SAMSUNG && it.isOpenTo(context) }?.component

/**
 * The recogniser set in the phone's settings, if it belongs to the system. AI apps register as recognisers
 * too, and the setting may be empty, name the on-device one, or name Samsung's, which is the other choice.
 * Then Google's speech service is used. Null leaves the choice to Android.
 */
fun defaultRecognizer(context: Context): ComponentName? {
    val services = recognitionServices(context).filter { it.isOpenTo(context) }
    val set = Settings.Secure.getString(context.contentResolver, "voice_recognition_service")?.let(ComponentName::unflattenFromString)
    val service = services.find { it.component == set }
        ?.takeIf { it.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0 && it.packageName !in listOf(ON_DEVICE_ONLY, SAMSUNG) }
        ?: services.find { it.packageName == GOOGLE_SPEECH }
    return service?.component
}

fun chosenRecognizer(context: Context): ComponentName? =
    (if (Store(context).recognizerChoice == RecognizerChoice.SAMSUNG) samsungRecognizer(context) else null) ?: defaultRecognizer(context)

/** For the log. */
fun recognizerName(context: Context) = chosenRecognizer(context)?.flattenToShortString() ?: "chosen by Android"

/** Longer than connecting to the speech service normally takes. */
const val CONNECT_MS = 1000L

/** The few calls used of [SpeechRecognizer], so that tests can count how many are alive. */
interface Recognizer {
    fun start(listener: RecognitionListener)
    fun stop()
    fun cancel()

    /** [connected] is false if it closes so early that the speech service may not have answered yet. */
    fun release(connected: Boolean)

    companion object {
        internal var factory: (Context) -> Recognizer = PlatformRecognizer::obtain
    }
}

class PlatformRecognizer private constructor(context: Context, private val service: ComponentName?) : Recognizer {
    // The application context, because a parked recogniser outlives the panel.
    private val speech = SpeechRecognizer.createSpeechRecognizer(context.applicationContext, service)

    override fun start(listener: RecognitionListener) {
        speech.setRecognitionListener(listener)
        speech.startListening(koreanSpeechIntent())
    }

    override fun stop() = speech.stopListening()
    override fun cancel() = speech.cancel()

    /**
     * Android 13 and 14 never close the connection of a recogniser that is destroyed while it is still
     * connecting, and an app may only have ten. So it is parked for a moment, cancelled, and then destroyed.
     */
    override fun release(connected: Boolean) {
        if (connected || Build.VERSION.SDK_INT >= 35) return speech.destroy()
        parked = this
        handler.postDelayed(::destroyParked, CONNECT_MS)
    }

    companion object {
        private val handler = Handler(Looper.getMainLooper())
        @SuppressLint("StaticFieldLeak") // holds the application context only, for a second
        private var parked: PlatformRecognizer? = null

        /** A panel that is opened again at once gets the parked one, so there are never two. */
        fun obtain(context: Context): Recognizer {
            val service = chosenRecognizer(context)
            val same = parked?.takeIf { it.service == service }
            if (same != null) parked = null
            destroyParked()
            return same ?: PlatformRecognizer(context, service)
        }

        private fun destroyParked() {
            handler.removeCallbacksAndMessages(null)
            parked?.speech?.destroy()
            parked = null
        }
    }
}
