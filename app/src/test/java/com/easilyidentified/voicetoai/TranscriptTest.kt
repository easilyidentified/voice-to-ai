package com.easilyidentified.voicetoai

import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptTest {
    private val t = Transcript()

    @Test fun joinsSegmentsAcrossPauses() {
        t.partial("내일 회의", 0)
        t.commit("내일 회의 자료를")
        t.partial("정리해", 0)
        assertEquals("내일 회의 자료를 정리해", t.text)
        t.commit("정리해 줘")
        assertEquals("내일 회의 자료를 정리해 줘", t.text)
    }

    @Test fun keepsLastPartialWhenFinalIsMissingOrEmpty() {
        t.partial("마지막 말", 0)
        t.partial("", 0)
        t.commit("")
        assertEquals("마지막 말", t.text)
        t.partial("까지", 0)
        t.commit(null)
        assertEquals("마지막 말 까지", t.text)
    }

    @Test fun silentSegmentAddsNothing() {
        t.commit("하나")
        t.commit(null)
        assertEquals("하나", t.text)
    }

    @Test fun speechAfterAnEditIsAppended() {
        t.commit("원래 말")
        t.replace("고친 말\n")
        t.commit("이어서")
        assertEquals("고친 말\n이어서", t.text)
    }

    @Test fun sharedTextWithoutClipboardIsOnlySpeech() {
        assertEquals("번역해 줘", buildSharedText(" 번역해 줘 ", null))
        assertEquals("번역해 줘", buildSharedText("번역해 줘", "  "))
    }

    @Test fun clipboardGoesBelowSpeechWithLabel() =
        assertEquals("번역해 줘\n\n[클립보드 내용]\nHello\n  world", buildSharedText("번역해 줘", "Hello\n  world"))

    @Test fun clipboardAloneKeepsItsLabel() = assertEquals("[클립보드 내용]\nHello", buildSharedText("", "Hello"))

    @Test fun historyKeepsNewestTwenty() {
        val all = (1L..25L).fold(emptyList<HistoryEntry>()) { acc, i -> addToHistory(acc, HistoryEntry(i, "말 $i")) }
        assertEquals(20, all.size)
        assertEquals(25L, all.first().time)
        assertEquals(6L, all.last().time)
    }

    @Test fun blankSpeechIsNotStored() = assertEquals(emptyList<HistoryEntry>(), addToHistory(emptyList(), HistoryEntry(1, " ")))
}
