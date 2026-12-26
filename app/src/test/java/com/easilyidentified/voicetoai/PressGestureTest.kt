package com.easilyidentified.voicetoai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PressGestureTest {
    private val g = PressGesture(slop = 20f, openMs = 200, tapMs = 450).apply { down(100f, 100f, 1000) }

    private fun holdAndSlide() {
        g.holdElapsed(1200)
        g.move(300f, 100f, 2000)
    }

    @Test fun veryShortTapOpensTapMode() = assertEquals(Outcome.OPEN_TAP, g.up(Target.EMPTY, 1080))

    @Test fun tapReleasedJustAfterPanelOpenedIsStillATap() {
        g.holdElapsed(1200)
        assertEquals(Outcome.OPEN_TAP, g.up(Target.EMPTY, 1400))
    }

    @Test fun quickSlideMovesTheButtonAndNeverSends() {
        g.move(150f, 100f, 1100)
        g.holdElapsed(1200)
        assertEquals(PressGesture.State.MOVING, g.state)
        assertEquals(Outcome.MOVED, g.up(Target.APP, 3000))
    }

    @Test fun fingerJitterIsNotAMove() {
        g.move(110f, 105f, 1100)
        assertEquals(PressGesture.State.PENDING, g.state)
    }

    @Test fun lateTimerStillCountsAsHold() {
        g.move(150f, 100f, 1300)
        assertEquals(PressGesture.State.PANEL, g.state)
    }

    @Test fun holdThenReleaseOnAppSends() {
        holdAndSlide()
        assertEquals(Outcome.SEND, g.up(Target.APP, 3000))
    }

    @Test fun fastSlideToAppAfterPanelOpensSends() {
        g.holdElapsed(1200)
        g.move(300f, 100f, 1300)
        assertEquals(Outcome.SEND, g.up(Target.APP, 1400))
    }

    @Test fun holdThenReleaseOnEmptySpaceOrCancelCancels() {
        for (t in listOf(Target.EMPTY, Target.CANCEL)) {
            g.down(100f, 100f, 1000)
            holdAndSlide()
            assertEquals(Outcome.CANCEL, g.up(t, 3000))
        }
    }

    @Test fun holdThenReleaseOnClipboardKeepsPanelOpen() {
        holdAndSlide()
        assertEquals(Outcome.OPEN_TAP, g.up(Target.CLIPBOARD, 3000))
    }

    @Test fun iconUnderTheStartingPointIsNotChosenWithoutSliding() {
        g.holdElapsed(1200)
        assertFalse(g.slid)
        assertEquals(Outcome.CANCEL, g.up(Target.APP, 3000))
    }

    @Test fun touchTakenBySystemKeepsPanelOpen() {
        holdAndSlide()
        assertEquals(Outcome.OPEN_TAP, g.aborted())
        assertEquals(Outcome.NONE, g.up(Target.APP, 3000))
    }

    @Test fun touchTakenBySystemBeforePanelDoesNothing() = assertEquals(Outcome.NONE, g.aborted())
}
