package com.easilyidentified.voicetoai

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

fun View.dp(v: Int) = context.dp(v)

fun Context.label(text: CharSequence, sp: Float = 16f, color: Int = R.color.text) = TextView(this).apply {
    this.text = text
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
    setTextColor(context.getColor(color))
}

fun Context.button(text: String, onClick: (View) -> Unit) = Button(this).apply {
    this.text = text
    isAllCaps = false
    minHeight = dp(48)
    minWidth = dp(48)
    setOnClickListener(onClick)
}

fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

fun wide(top: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = top }

fun share(weight: Float = 1f) = LinearLayout.LayoutParams(0, WRAP_CONTENT, weight)

fun Context.copyText(text: String) =
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("말한 글", text))
