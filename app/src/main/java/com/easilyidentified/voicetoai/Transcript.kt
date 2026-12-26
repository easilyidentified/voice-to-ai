package com.easilyidentified.voicetoai

/**
 * Joins what a recogniser reports into one text.
 *
 * Within one session a new hypothesis is normally a better version of the current phrase and replaces
 * it. But some recognisers silently start over with the next phrase after a pause, and their final
 * result may hold only that phrase. Nothing in the callbacks says so, so the texts are compared.
 * When in doubt both are kept: a repeated word can be deleted, a lost one cannot be brought back.
 */
class Transcript {
    /** Finished sessions and text the user edited. Never changed by the recogniser. */
    private var committed = ""

    /** Earlier phrases of the running session. */
    private val phrases = mutableListOf<String>()
    private var current = ""
    private var changedAt = 0L

    /** The last split came without a pause, so it may turn out to be a brief hiccup of the recogniser. */
    private var doubtful = false

    val text get() = join(committed, session())

    /** [now] is any steady clock in ms. Returns what was done, for the log. */
    fun partial(hypothesis: String?, now: Long): String {
        // Some recognisers send an empty partial just before the final result.
        val new = hypothesis?.trim().orEmpty()
        if (new.isEmpty()) return "empty"
        if (new == current) return "same"
        val paused = now - changedAt >= PAUSE_MS
        changedAt = now
        if (current.isEmpty()) {
            current = new
            return "first"
        }
        if (coversSession(new)) return "whole"
        if (doubtful && revises(phrases.last(), new, SURE)) {
            phrases.removeAt(phrases.lastIndex)
            doubtful = false
            current = new
            return "healed"
        }
        val firstGuess = !paused && (size(current) <= SHORT || size(new) >= size(current))
        if (firstGuess || revises(current, new, if (paused) SURE else LIKELY)) {
            current = new
            return "revised"
        }
        phrases += current
        current = new
        doubtful = !paused
        return "new-phrase"
    }

    /** Ends the session, or a segment of it. Without a final result the last partial is kept. */
    fun commit(final: String? = null): String {
        val new = final?.trim().orEmpty()
        val done = when {
            new.isEmpty() -> "kept"
            current.isEmpty() -> { current = new; "first" }
            coversSession(new) -> "whole"
            revises(current, new, LIKELY) || size(current) <= 2 -> { current = new; "revised" }
            // The final result holds only the end, or a small part, of what was already heard.
            similarity(squeeze(new).reversed(), squeeze(current).reversed()) >= SURE -> "kept-longer"
            similarity(squeeze(new), squeeze(current)) >= SURE -> {
                if (size(new) * 2 >= size(current)) { current = new; "revised" } else "kept-longer"
            }
            else -> { phrases += current; current = new; "new-phrase" }
        }
        committed = text
        phrases.clear()
        current = ""
        doubtful = false
        return done
    }

    fun replace(edited: String) {
        committed = edited
        phrases.clear()
        current = ""
        doubtful = false
    }

    private fun session() = (phrases + current).fold("", ::join)

    /** The hypothesis repeats everything since the session began, not only the current phrase. */
    private fun coversSession(new: String): Boolean {
        if (phrases.isEmpty() || !revises(session(), new, SURE)) return false
        phrases.clear()
        doubtful = false
        current = new
        return true
    }

    private fun revises(old: String, new: String, threshold: Float): Boolean {
        if (similarity(squeeze(old), squeeze(new)) >= threshold) return true
        // "이천이십육 년" becomes "2026년" in a final result: compare what is left without the numbers.
        if (new.none(Char::isDigit) || old.any(Char::isDigit)) return false
        val oldRest = squeeze(old).filter { it !in NUMERALS }
        val newRest = squeeze(new).filter { !it.isDigit() && it !in NUMERALS }
        return if (oldRest.isEmpty()) newRest.isEmpty() else similarity(oldRest, newRest) >= threshold
    }

    /** How much of [old] is found again, in order, at the start of [new]: 1 is all of it. */
    private fun similarity(old: String, new: String): Float {
        if (old.isEmpty()) return 0f
        val start = new.take(old.length * 2)
        var row = IntArray(start.length + 1) { it }
        for (i in old.indices) {
            val next = IntArray(start.length + 1)
            next[0] = i + 1
            for (j in start.indices) {
                next[j + 1] = minOf(row[j] + if (old[i] == start[j]) 0 else 1, row[j + 1] + 1, next[j] + 1)
            }
            row = next
        }
        return 1 - row.min().toFloat() / old.length
    }

    private fun squeeze(s: String) = s.filter(Char::isLetterOrDigit).lowercase()

    private fun size(s: String) = squeeze(s).length

    private fun join(a: String, b: String) = when {
        a.isBlank() -> b
        b.isEmpty() -> a
        a.last().isWhitespace() -> a + b
        else -> "$a $b"
    }

    private companion object {
        const val PAUSE_MS = 900L
        const val SHORT = 4
        const val LIKELY = .5f
        const val SURE = .7f
        const val NUMERALS = "영공일이삼사오육륙칠팔구십백천만"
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
