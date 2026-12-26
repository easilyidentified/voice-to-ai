package com.easilyidentified.voicetoai

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.format.DateUtils
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

class HistoryActivity : Activity() {
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = column().apply { setPadding(dp(20), dp(12), dp(20), dp(32)) }
        setContentView(ScrollView(this).apply { addView(list); fitsSystemWindows = true })
    }

    override fun onResume() {
        super.onResume()
        show()
    }

    private fun show() {
        val store = Store(this)
        val entries = store.history
        list.removeAllViews()
        list.addView(label(getString(R.string.history_title), 28f).apply { isAccessibilityHeading = true })
        if (entries.isEmpty()) {
            list.addView(label("아직 기록이 없습니다."))
            return
        }
        list.addView(button("모두 지우기") {
            AlertDialog.Builder(this)
                .setMessage("말한 기록 ${entries.size}개를 모두 지울까요? 되돌릴 수 없습니다.")
                .setPositiveButton("지우기") { _, _ -> store.history = emptyList(); show() }
                .setNegativeButton("취소", null)
                .show()
        })
        for (entry in entries) {
            val time = DateUtils.formatDateTime(
                this, entry.time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME,
            )
            list.addView(label(time, 13f, R.color.text_dim), wide(dp(18)))
            list.addView(label(entry.text).apply { setTextIsSelectable(true) })
            list.addView(button("복사") {
                copyText(entry.text)
                Toast.makeText(this, "복사했습니다", Toast.LENGTH_SHORT).show()
            }.apply { contentDescription = "$time 글 복사" }, wide())
        }
    }
}
