package com.easilyidentified.voicetoai

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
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

    /** Null until the user changes the preselection. */
    var chosenPackages: List<String>?
        get() = prefs.getString("apps", null)?.split('\n')?.filter { it.isNotEmpty() }
        set(v) = prefs.edit { putString("apps", v.orEmpty().joinToString("\n")) }

    /** Version 0.3 also stored AUTO and ON_DEVICE, which are gone. They count as DEFAULT. */
    var recognizerChoice: RecognizerChoice
        get() = RecognizerChoice.entries.find { it.name == prefs.getString("recognizer", null) } ?: RecognizerChoice.DEFAULT
        set(v) = prefs.edit { putString("recognizer", v.name) }

    /** Error with which Samsung's recogniser turned this app away, or 0. */
    var samsungRefused: Int
        get() = prefs.getInt("samsungRefused", 0)
        set(v) = prefs.edit { putInt("samsungRefused", v) }

    /** Callback order of the last uses, oldest first, without any spoken words. Version 0.2 kept one, as "speechLog". */
    var speechLogs: List<String>
        get() = prefs.getString("speechLogs", null)?.let { JSONArray(it) }?.let { a -> List(a.length()) { a.getString(it) } }
            ?: listOfNotNull(prefs.getString("speechLog", null))
        set(v) = prefs.edit { putString("speechLogs", JSONArray(v).toString()).remove("speechLog") }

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

private fun shareApps(context: Context) = context.packageManager
    .queryIntentActivities(Intent(Intent.ACTION_SEND).setType("text/plain"), 0)
    .map { it.activityInfo.applicationInfo }
    .distinctBy { it.packageName }
    .filter { it.packageName != context.packageName }

private fun ApplicationInfo.load(context: Context) =
    context.packageManager.let { AiApp(packageName, loadLabel(it).toString(), loadIcon(it)) }

fun installedShareApps(context: Context): List<AiApp> = shareApps(context).map { it.load(context) }.sortedBy { it.label }

/** Loads only the icons it needs. All of them can take a second, and the panel waits for this. */
fun chosenApps(context: Context): List<AiApp> {
    val installed = shareApps(context)
    return (Store(context).chosenPackages ?: PRESELECTED)
        .mapNotNull { name -> installed.find { it.packageName == name } }.take(Fan.MAX_APPS).map { it.load(context) }
}
