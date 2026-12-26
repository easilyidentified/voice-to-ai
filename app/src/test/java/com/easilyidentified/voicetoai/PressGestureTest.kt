package com.easilyidentified.voicetoai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PressGestureTest {
    private val g = PressGesture(slop = 24f, tapMs = 350).apply { down(100f, 100f, 1000) }

    @Test fun shortTapKeepsPanelOpen() = assertEquals(Outcome.TAP_MODE, g.up(Target.EMPTY, 1200))

    @Test fun jitterIsStillATap() {
        g.move(110f, 108f)
        assertFalse(g.slid)
        assertEquals(Outcome.TAP_MODE, g.up(Target.EMPTY, 1200))
    }

    @Test fun longHoldWithoutSlidingCancels() = assertEquals(Outcome.CANCEL, g.up(Target.EMPTY, 3000))

    @Test fun releaseOnAppSends() {
        g.move(40f, 100f)
        assertEquals(Outcome.SEND, g.up(Target.APP, 3000))
    }

    @Test fun fastSlideToAppSendsToo() {
        g.move(40f, 100f)
        assertEquals(Outcome.SEND, g.up(Target.APP, 1150))
    }

    @Test fun releaseOnEmptySpaceCancelsEvenWhenFast() {
        g.move(40f, 100f)
        assertEquals(Outcome.CANCEL, g.up(Target.EMPTY, 1150))
    }

    @Test fun returningToTheButtonCancels() {
        g.move(40f, 100f)
        g.move(100f, 100f)
        assertTrue(g.slid)
        assertEquals(Outcome.CANCEL, g.up(Target.EMPTY, 3000))
    }

    @Test fun releaseOnClipboardKeepsPanelOpen() {
        g.move(40f, 0f)
        assertEquals(Outcome.TAP_MODE, g.up(Target.CLIPBOARD, 3000))
    }

    @Test fun nothingIsChosenWithoutSliding() = assertEquals(Outcome.CANCEL, g.up(Target.APP, 3000))

    @Test fun touchTakenBySystemKeepsPanelOpen() {
        g.move(40f, 100f)
        assertEquals(Outcome.TAP_MODE, g.aborted())
        assertEquals(Outcome.NONE, g.up(Target.APP, 3000))
        assertEquals(Outcome.NONE, g.aborted())
    }
}
