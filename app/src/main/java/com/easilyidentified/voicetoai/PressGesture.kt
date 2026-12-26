package com.easilyidentified.voicetoai

import kotlin.math.hypot

enum class Target { APP, CLIPBOARD, EMPTY }

enum class Outcome { NONE, TAP_MODE, SEND, CANCEL }

/**
 * Decides what one touch on the edge line means. The panel opens as soon as the finger goes down.
 * Released before [tapMs] without sliding: the panel stays open for hands-free use (tap mode).
 * Otherwise the release point decides. Times are in ms, distances in px.
 */
class PressGesture(private val slop: Float, private val tapMs: Long = 350) {
    var pressed = false
        private set

    /** Nothing can be chosen before the finger has really moved, wherever on the line it started. */
    var slid = false
        private set

    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L

    fun down(x: Float, y: Float, time: Long) {
        pressed = true
        slid = false
        downX = x
        downY = y
        downAt = time
    }

    fun move(x: Float, y: Float) {
        if (pressed && hypot(x - downX, y - downY) > slop) slid = true
    }

    fun up(target: Target, time: Long): Outcome {
        if (!pressed) return Outcome.NONE
        val chose = slid
        pressed = false
        slid = false
        return when {
            !chose -> if (time - downAt < tapMs) Outcome.TAP_MODE else Outcome.CANCEL
            target == Target.APP -> Outcome.SEND
            // Keeps the panel open so that switching the clipboard on does not throw the speech away.
            target == Target.CLIPBOARD -> Outcome.TAP_MODE
            else -> Outcome.CANCEL
        }
    }

    /** The system took the touch away. The user did not choose anything, so nothing is sent or dropped. */
    fun aborted(): Outcome {
        val was = pressed
        pressed = false
        slid = false
        return if (was) Outcome.TAP_MODE else Outcome.NONE
    }
}
