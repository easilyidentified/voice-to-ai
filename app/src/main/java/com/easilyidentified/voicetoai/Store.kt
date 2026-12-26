package com.easilyidentified.voicetoai

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** Everything the app remembers. It stays in private preferences on the phone. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("app", Context.MODE_PRIVATE)

    var buttonOn: Boolean
        get() = prefs.getBoolean("buttonOn", false)
        set(v) = prefs.edit { putBoolean("buttonOn", v) }

    var buttonOnLeft: Boolean
        get() = prefs.getBoolean("buttonOnLeft", false)
        set(v) = prefs.edit { putBoolean("buttonOnLeft", v) }

    /** Height of the centre as a fraction of the screen, so that it survives rotation. */
    var buttonY: Float
        get() = prefs.getFloat("buttonY", 0.66f)
        set(v) = prefs.edit { putFloat("buttonY", v) }

    /** The line lies outside the zone of the back gesture, because that gesture took a touch before. */
    var lineInset: Boolean
        get() = prefs.getBoolean("lineInset", false)
        set(v) = prefs.edit { putBoolean("lineInset", v) }

    /** False once the phone reported that it has no on-device Korean. */
    var onDeviceKorean: Boolean
        get() = prefs.getBoolean("onDeviceKorean", true)
        set(v) = prefs.edit { putBoolean("onDeviceKorean", v) }

    /** Null until the user changes the preselection. */
    var chosenPackages: List<String>?
        get() = prefs.getString("apps", null)?.split('\n')?.filter { it.isNotEmpty() }
        set(v) = prefs.edit { putString("apps", v.orEmpty().joinToString("\n")) }

    /** Callback order of the last use, without any spoken words. */
    var speechLog: String?
        get() = prefs.getString("speechLog", null)
        set(v) = prefs.edit { putString("speechLog", v) }

    var history: List<HistoryEntry>
        get() {
            val array = JSONArray(prefs.getString("history", "[]"))
            return List(array.length()) { i ->
                array.getJSONObject(i).let { HistoryEntry(it.getLong("time"), it.getString("text")) }
            }
        }
        set(v) = prefs.edit {
            putString("history", JSONArray(v.map { JSONObject().put("time", it.time).put("text", it.text) }).toString())
        }
}

class AiApp(val packageName: String, val label: String, val icon: Drawable)

/** Package names confirmed on Google Play on 2026-12-27. */
val PRESELECTED = listOf("com.facebook.aura", "com.anthropic.claude", "com.pickle.client")

fun installedShareApps(context: Context): List<AiApp> {
    val pm = context.packageManager
    return pm.queryIntentActivities(Intent(Intent.ACTION_SEND).setType("text/plain"), 0)
        .map { it.activityInfo.applicationInfo }
        .distinctBy { it.packageName }
        .filter { it.packageName != context.packageName }
        .map { AiApp(it.packageName, it.loadLabel(pm).toString(), it.loadIcon(pm)) }
        .sortedBy { it.label }
}

fun chosenApps(context: Context, installed: List<AiApp> = installedShareApps(context)): List<AiApp> =
    (Store(context).chosenPackages ?: PRESELECTED).mapNotNull { name -> installed.find { it.packageName == name } }.take(Fan.MAX_APPS)
