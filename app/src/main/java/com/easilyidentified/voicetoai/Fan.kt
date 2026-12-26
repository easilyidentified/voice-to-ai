package com.easilyidentified.voicetoai

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Where the icons lie around the button, and which one a finger points at.
 * All lengths are in dp, relative to the button centre, y pointing down. Angles are for the right
 * edge: 90 is up, 180 points into the screen. The left edge is the mirror image.
 */
object Fan {
    /** Button centre to icon centre, for up to five apps. The one place to change how far the icons fan out. */
    private const val DISTANCE = 76f

    /** Between icon centres, so that every icon has a full touch target. */
    private const val MIN_GAP = 48f

    /** Button centre to screen edge. */
    const val HUB_INSET = 34f

    const val MAX_APPS = 7

    /** Position of the clipboard dot. */
    const val CLIP_X = -85f
    fun clipY(count: Int) = -(distance(count) + 78f)

    private const val ACTIVE_FROM = 42f
    private const val ACTIVE_BEYOND = 48f
    private const val SPREAD = 160f
    private const val STEP = 40f
    private const val TOLERANCE = 26f

    private fun step(count: Int) = if (count < 2) STEP else minOf(STEP, SPREAD / (count - 1))

    /** Six or seven apps need a little more than [DISTANCE] to keep [MIN_GAP]. */
    fun distance(count: Int) = maxOf(DISTANCE, MIN_GAP / 2 / sin(step(count) / 2 * PI / 180).toFloat())

    /** Evenly spaced and centred on the direction into the screen, from top to bottom. */
    fun angles(count: Int) = List(count) { 180f + (it - (count - 1) / 2f) * step(count) }

    fun x(index: Int, count: Int, onLeft: Boolean) =
        mirror(cos(angles(count)[index] * PI / 180).toFloat() * distance(count), onLeft)

    fun y(index: Int, count: Int) = -sin(angles(count)[index] * PI / 180).toFloat() * distance(count)

    fun mirror(x: Float, onLeft: Boolean) = if (onLeft) -x else x

    /** Index of the icon in the direction of the finger, or -1 at the button, too far away, or off to the side. */
    fun aim(dx: Float, dy: Float, count: Int, onLeft: Boolean): Int {
        if (hypot(dx, dy) !in ACTIVE_FROM..distance(count) + ACTIVE_BEYOND) return -1
        val angle = (atan2(-dy, mirror(dx, onLeft)) * 180 / PI.toFloat() + 360) % 360
        val angles = angles(count)
        val nearest = angles.indices.minByOrNull { abs(angles[it] - angle) } ?: return -1
        return if (abs(angles[nearest] - angle) < TOLERANCE) nearest else -1
    }

    /** Heights at which the button leaves room for the speech and the clipboard line above and the fan below. */
    fun heights(screen: Float): ClosedFloatingPointRange<Float> {
        val top = minOf(340f, screen / 2)
        return top..maxOf(top, screen - 170f)
    }
}
