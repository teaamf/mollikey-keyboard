package dev.mollikey.core.runtime

import dev.mollikey.core.model.Binding
import dev.mollikey.core.model.Trigger
import dev.mollikey.core.resolve.Timing
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Pure gesture recognizer (SPEC §5). Positions are in dp and times in ms. Timing comes from the pressed key's resolved
 * interaction timing. The recognizer knows which triggers that key binds, so an unbound LONG_PRESS, REPEAT or
 * DOUBLE_TAP never delays or suppresses a TAP.
 *
 * Temporal triggers:
 * - LONG_PRESS fires once after `longPressMs` if the finger has not moved beyond the touch slop.
 * - REPEAT fires after `repeatInitialDelayMs`, then every `repeatIntervalMs` while held (movement does not stop it);
 *   it stops on release or cancel, and a release after repeating began fires no TAP.
 */
class GestureRecognizer {
    sealed class Output {
        /** Fire [trigger] on the key pressed at down time. */
        data class Fire(val trigger: Trigger) : Output()
        /** One pointer sample can cross several movement thresholds in the same direction. */
        data class DragSteps(val trigger: Trigger, val count: Int) : Output()
        /** Release after a long press; the host decides (e.g. select the popup key under the finger). */
        data class ReleasedAt(val x: Float, val y: Float) : Output()
        data object Cancelled : Output()
        data object None : Output()
    }

    private var t: Timing? = null
    private var downX = 0f; private var downY = 0f; private var downTime = 0L
    private var bound: Set<Trigger> = emptySet()
    private var active = false
    private var longFired = false
    private var moved = false
    private var repeating = false
    private enum class DragAxis { HORIZONTAL, VERTICAL }
    private var dragAxis: DragAxis? = null
    private var stepOrigin = 0.0
    private var usesDragSteps = false
    private var stepDistances: Map<Trigger, Double> = emptyMap()
    private var nextRepeatAt = Long.MAX_VALUE
    private var lastTapTime = Long.MIN_VALUE / 2
    private var lastTapKey: Any? = null
    private var key: Any? = null

    fun down(key: Any, boundTriggers: Set<Trigger>, timing: Timing, x: Float, y: Float, time: Long,
             stepDistancesDp: Map<Trigger, Float> = emptyMap()) {
        this.key = key; bound = boundTriggers; t = timing; downX = x; downY = y; downTime = time
        active = true; longFired = false; moved = false; repeating = false
        dragAxis = null
        usesDragSteps = boundTriggers.any { it.stepDirection != null }
        // Use the authored decimal as the step size. Widening the stored Float would carry its approximation
        // into every crossing, so the error would accumulate even when pointer samples land on exact multiples.
        stepDistances = if (stepDistancesDp.isEmpty()) emptyMap() else {
            stepDistancesDp.filterValues { it in Binding.STEP_DISTANCE_RANGE }
                .mapValues { (_, distance) -> distance.toString().toDouble() }
        }
        nextRepeatAt = if (Trigger.REPEAT in bound) time + timing.repeatInitialDelayMs else Long.MAX_VALUE
    }

    /** Call at (or after) [nextDeadline] while the finger is down. Fires at most one trigger per call. */
    fun tick(time: Long): Output {
        val t = t ?: return Output.None
        if (!active || dragAxis != null) return Output.None
        if (Trigger.REPEAT in bound && time >= nextRepeatAt) {
            repeating = true
            // Never burst: if the host was late, the next repeat is one interval from now.
            nextRepeatAt = (nextRepeatAt + t.repeatIntervalMs).let { if (it > time) it else time + t.repeatIntervalMs }
            return Output.Fire(Trigger.REPEAT)
        }
        if (holdDue(t, time)) {
            longFired = true; return Output.Fire(Trigger.LONG_PRESS)
        }
        return Output.None
    }

    /** When the host should call [tick] next, or null if nothing time-based is pending. */
    fun nextDeadline(): Long? {
        val t = t ?: return null
        if (!active || dragAxis != null) return null
        val long = if (Trigger.LONG_PRESS in bound && !longFired && !moved) downTime + t.longPressMs else null
        val rep = if (Trigger.REPEAT in bound) nextRepeatAt else null
        return listOfNotNull(long, rep).minOrNull()
    }

    fun move(x: Float, y: Float, time: Long = downTime): Output {
        val t = t ?: return Output.None
        if (!active) return Output.None
        if (hypot(x - downX, y - downY) > t.touchSlopDp) moved = true
        if (usesDragSteps && dragAxis == null && !repeating && holdDue(t, time)) {
            longFired = true
            return Output.Fire(Trigger.LONG_PRESS)
        }
        return dragStepsAt(x, y)
    }

    private fun holdDue(t: Timing, time: Long): Boolean =
        !longFired && !moved && Trigger.LONG_PRESS in bound && time - downTime >= t.longPressMs

    private fun dragStepsAt(x: Float, y: Float): Output {
        if (!usesDragSteps || longFired || repeating || !x.isFinite() || !y.isFinite()) return Output.None
        val axis = dragAxis ?: if (abs(x - downX) >= abs(y - downY)) DragAxis.HORIZONTAL else DragAxis.VERTICAL
        val position = (if (axis == DragAxis.HORIZONTAL) x else y).toDouble()
        val origin = if (dragAxis != null) stepOrigin else (if (axis == DragAxis.HORIZONTAL) downX else downY).toDouble()
        val delta = position - origin
        val trigger = when (axis) {
            DragAxis.HORIZONTAL -> if (delta < 0) Trigger.DRAG_STEP_LEFT else Trigger.DRAG_STEP_RIGHT
            DragAxis.VERTICAL -> if (delta < 0) Trigger.DRAG_STEP_UP else Trigger.DRAG_STEP_DOWN
        }
        if (trigger !in bound) return Output.None
        val distance = stepDistances[trigger] ?: Binding.DEFAULT_STEP_DISTANCE_DP.toDouble()
        // Screen coordinates and their conversion to dp can differ from an exact sample by a fraction of a pixel.
        val steps = (abs(delta) + 0.0001) / distance
        if (!steps.isFinite() || steps < 1 || steps > Int.MAX_VALUE) return Output.None
        val count = steps.toInt()
        dragAxis = axis
        stepOrigin = origin + (if (delta < 0) -count else count) * distance
        lastTapKey = null
        return Output.DragSteps(trigger, count)
    }

    /** [insideKey]: whether the release point is still inside the pressed key's bounds. */
    fun up(x: Float, y: Float, time: Long, insideKey: Boolean): Output {
        val t = t ?: return Output.None
        if (!active) return Output.None
        val dx = x - downX; val dy = y - downY
        val distance = hypot(dx, dy)
        val overdueHold = !repeating && distance <= t.touchSlopDp && holdDue(t, time)
        val claimedEarlier = dragAxis != null
        val steps = dragStepsAt(x, y)
        active = false
        // An unclaimed touch that stayed within slop through the hold deadline still owes its hold.
        if (!claimedEarlier && steps is Output.DragSteps && insideKey && overdueHold) {
            return Output.Fire(Trigger.LONG_PRESS)
        }
        if (dragAxis != null) return steps
        if (repeating) return Output.None
        if (longFired) return Output.ReleasedAt(x, y)
        if (distance >= t.swipeMinDp) {
            val trig = if (abs(dx) >= abs(dy)) (if (dx > 0) Trigger.SWIPE_RIGHT else Trigger.SWIPE_LEFT)
            else (if (dy > 0) Trigger.SWIPE_DOWN else Trigger.SWIPE_UP)
            if (trig in bound) return Output.Fire(trig)
        }
        if (!insideKey) return Output.Cancelled
        // A busy host may deliver UP before its queued timer. An eligible held key still means LONG_PRESS,
        // never an accidental TAP; movement/cancellation and already-fired long presses keep their usual paths.
        if (overdueHold) return Output.Fire(Trigger.LONG_PRESS)
        if (Trigger.DOUBLE_TAP in bound && lastTapKey == key && time - lastTapTime <= t.doubleTapMs) {
            lastTapKey = null; return Output.Fire(Trigger.DOUBLE_TAP)
        }
        lastTapTime = time; lastTapKey = key
        return if (Trigger.TAP in bound) Output.Fire(Trigger.TAP) else Output.None
    }

    fun cancel(): Output { active = false; repeating = false; dragAxis = null; return Output.Cancelled }
}
