package com.easilyidentified.voicetoai

/** Joins the segments a recogniser returns when it stops at every pause. */
class Transcript {
    private var committed = ""
    private var partial = ""

    val text get() = join(committed, partial)

    fun partial(segment: String?) {
        // Some recognisers send an empty partial just before the final result.
        if (!segment.isNullOrBlank()) partial = segment.trim()
    }

    /** Ends the segment. Without a final result the last partial is kept. */
    fun commit(final: String? = null) {
        committed = join(committed, if (final.isNullOrBlank()) partial else final.trim())
        partial = ""
    }

    fun replace(edited: String) {
        committed = edited
        partial = ""
    }

    private fun join(a: String, b: String) = when {
        a.isBlank() -> b
        b.isEmpty() -> a
        a.last().isWhitespace() -> a + b
        else -> "$a $b"
    }
}

const val CLIPBOARD_LABEL = "[클립보드 내용]"

fun buildSharedText(speech: String, clipText: String?): String =
    listOfNotNull(
        speech.trim().ifEmpty { null },
        clipText?.takeIf { it.isNotBlank() }?.let { "$CLIPBOARD_LABEL\n$it" },
    ).joinToString("\n\n")

const val HISTORY_LIMIT = 20

data class HistoryEntry(val time: Long, val text: String)

/** Newest first. */
fun addToHistory(entries: List<HistoryEntry>, entry: HistoryEntry): List<HistoryEntry> =
    if (entry.text.isBlank()) entries else (listOf(entry) + entries).take(HISTORY_LIMIT)
