package com.easilyidentified.voicetoai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class FanTest {
    @Test fun fiveAppsMatchTheApprovedDesign() = assertEquals(listOf(100f, 140f, 180f, 220f, 260f), Fan.angles(5))

    @Test fun fewerAppsStayCentred() {
        assertEquals(listOf(180f), Fan.angles(1))
        assertEquals(listOf(140f, 180f, 220f), Fan.angles(3))
        assertEquals(emptyList<Float>(), Fan.angles(0))
    }

    @Test fun upToFiveAppsStayAt76dpAndMoreGoOnlyAsFarAsNeeded() {
        for (count in 1..5) assertEquals(76f, Fan.distance(count), 0f)
        assertEquals(87.1f, Fan.distance(6), .1f)
        assertEquals(104.1f, Fan.distance(7), .1f)
    }

    @Test fun iconCentresKeep48dp() {
        for (count in 2..Fan.MAX_APPS) for (i in 1 until count) {
            val gap = hypot(Fan.x(i, count, false) - Fan.x(i - 1, count, false), Fan.y(i, count) - Fan.y(i - 1, count))
            assertTrue("$count apps: $gap", gap >= 47.99f)
        }
    }

    @Test fun pointingPartOfTheWayIsEnoughOnBothEdges() {
        for (onLeft in listOf(false, true)) for (count in 1..Fan.MAX_APPS) for (i in 0 until count) {
            assertEquals(i, Fan.aim(Fan.x(i, count, onLeft) * .6f, Fan.y(i, count) * .6f, count, onLeft))
        }
    }

    @Test fun activeFrom42To124dp() {
        assertEquals(-1, Fan.aim(-41f, 0f, 5, false))
        assertEquals(2, Fan.aim(-43f, 0f, 5, false))
        assertEquals(2, Fan.aim(-123f, 0f, 5, false))
        assertEquals(-1, Fan.aim(-125f, 0f, 5, false))
        assertEquals("towards the edge", -1, Fan.aim(60f, 0f, 5, false))
        assertEquals("no apps", -1, Fan.aim(-60f, 0f, 0, false))
    }

    @Test fun clipboardDotIsOutsideTheIconZone() {
        for (count in 1..Fan.MAX_APPS) assertEquals(-1, Fan.aim(Fan.CLIP_X, Fan.clipY(count), count, false))
    }

    @Test fun heightsLeaveRoomAlsoInLandscape() {
        assertEquals(340f..630f, Fan.heights(800f))
        assertEquals(180f..190f, Fan.heights(360f))
        assertEquals(150f..150f, Fan.heights(300f))
    }
}
