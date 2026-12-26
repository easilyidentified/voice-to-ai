package com.easilyidentified.voicetoai

import kotlin.math.hypot

enum class Target { APP, CLIPBOARD, CANCEL, EMPTY }

enum class Outcome { NONE, MOVED, OPEN_TAP, SEND, CANCEL }

/**
 * Decides what one touch on the floating button means. Times are in ms, distances in px.
 *
 * Slid away before [openMs]: the button is being moved. Still in place at [openMs]: the panel opens.
 * Released before [tapMs] without sliding: tap mode. Otherwise the release point decides.
 */
class PressGesture(private val slop: Float, val openMs: Long = 200, private val tapMs: Long = 450) {
    enum class State { IDLE, PENDING, MOVING, PANEL }

    var state = State.IDLE
        private set

    /** Targets count only after the finger left its starting point, which may lie on top of an icon. */
    var slid = false
        private set

    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L

    fun down(x: Float, y: Float, time: Long) {
        state = State.PENDING
        slid = false
        downX = x
        downY = y
        downAt = time
    }

    fun move(x: Float, y: Float, time: Long) {
        holdElapsed(time)
        if (hypot(x - downX, y - downY) <= slop) return
        if (state == State.PENDING) state = State.MOVING
        if (state == State.PANEL) slid = true
    }

    fun holdElapsed(time: Long) {
        if (state == State.PENDING && time - downAt >= openMs) state = State.PANEL
    }

    fun up(target: Target, time: Long): Outcome {
        val ended = state
        val chose = slid
        state = State.IDLE
        slid = false
        return when (ended) {
            State.IDLE -> Outcome.NONE
            State.MOVING -> Outcome.MOVED
            State.PENDING -> Outcome.OPEN_TAP
            State.PANEL -> when {
                !chose -> if (time - downAt < tapMs) Outcome.OPEN_TAP else Outcome.CANCEL
                target == Target.APP -> Outcome.SEND
                // Keeps the panel open so that switching the clipboard on does not throw the speech away.
                target == Target.CLIPBOARD -> Outcome.OPEN_TAP
                else -> Outcome.CANCEL
            }
        }
    }

    /** The system took the touch away. The user did not choose anything, so nothing is sent or dropped. */
    fun aborted(): Outcome {
        val ended = state
        state = State.IDLE
        slid = false
        return when (ended) {
            State.PANEL -> Outcome.OPEN_TAP
            State.MOVING -> Outcome.MOVED
            else -> Outcome.NONE
        }
    }
}
