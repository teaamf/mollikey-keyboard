package dev.mollikey.app.ime

import android.annotation.SuppressLint
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import dev.mollikey.app.R
import dev.mollikey.core.compile.CompiledKey
import dev.mollikey.core.compile.KeyFace
import dev.mollikey.core.edit.Describe
import dev.mollikey.core.model.Effect
import dev.mollikey.core.model.HapticStrength
import dev.mollikey.core.model.Trigger
import dev.mollikey.core.runtime.GestureRecognizer
import dev.mollikey.core.runtime.KeyboardSession
import kotlin.math.hypot

internal val steppedDragActions = mapOf(
    R.id.accessibility_drag_step_up to Trigger.DRAG_STEP_UP,
    R.id.accessibility_drag_step_down to Trigger.DRAG_STEP_DOWN,
    R.id.accessibility_drag_step_left to Trigger.DRAG_STEP_LEFT,
    R.id.accessibility_drag_step_right to Trigger.DRAG_STEP_RIGHT,
)

internal fun KeyFace.hasSameDragBindings(other: KeyFace): Boolean =
    stepDistancesDp == other.stepDistancesDp && steppedDragActions.values.all { bindings[it] == other.bindings[it] }

internal fun KeyboardSession.dragActionLabel(key: CompiledKey, trigger: Trigger): String =
    describe(key, trigger)?.let { "${Describe.trigger(trigger)}: $it" } ?: Describe.trigger(trigger)

internal fun View.performKeyHaptic(strength: HapticStrength) {
    performHapticFeedback(when (strength) {
        HapticStrength.LIGHT -> HapticFeedbackConstants.KEYBOARD_TAP
        HapticStrength.MEDIUM -> HapticFeedbackConstants.VIRTUAL_KEY
        HapticStrength.STRONG -> HapticFeedbackConstants.LONG_PRESS
    })
}

/** A measured distance triggers an editor action, so use the touch samples before Android predicts positions. */
internal fun View.requestUnbufferedSteps(event: MotionEvent) {
    if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
        // The platform accepts down and move for this request. A rollover can start a step on a pointer down.
        val sample = MotionEvent.obtainNoHistory(event)
        try {
            sample.action = MotionEvent.ACTION_MOVE
            requestUnbufferedDispatch(sample)
        } finally {
            sample.recycle()
        }
    } else requestUnbufferedDispatch(event)
}

/** Adapts authored toolbar keys to the grid's touch ownership and stepped-drag rules. */
@SuppressLint("ClickableViewAccessibility")
internal class ToolbarKeyGestures(
    private val view: View,
    private val session: KeyboardSession,
    private val key: CompiledKey,
    private val isCurrent: () -> Boolean,
    private val pressChanged: (ToolbarKeyGestures, Long?) -> Unit,
    private val popupOpened: (View, String) -> Unit,
    private val finishPopup: (String, Float, Float, Boolean) -> Unit,
) : View.OnTouchListener, View.OnAttachStateChangeListener {
    private class Press(
        val pointer: Int, val group: String, var face: KeyFace, val originX: Float, val originY: Float,
        var lastScreenX: Float, var lastScreenY: Float,
    ) {
        var dragging = false
        var timer: Trigger? = null
        var openedPopup: String? = null
    }

    private val recognizer = GestureRecognizer()
    private var press: Press? = null
    private val density = view.resources.displayMetrics.density
    private val location = IntArray(2)
    private val tick = Runnable {
        val held = press ?: return@Runnable
        if (!continues(held)) { cancel(); return@Runnable }
        dispatch(held, recognizer.tick(SystemClock.uptimeMillis()))
        schedule()
    }

    init {
        view.setOnTouchListener(this)
        view.addOnAttachStateChangeListener(this)
        if (Trigger.TAP in session.face(key).bindings) {
            view.setOnClickListener {
                if (isCurrent() && view.isAttachedToWindow) {
                    if (press == null) session.pressFeedback(key)?.haptic?.let(view::performKeyHaptic)
                    trigger(Trigger.TAP)
                }
            }
        } else {
            view.setOnClickListener(null)
            view.isClickable = false
        }
        for ((id, trigger) in steppedDragActions) {
            if (!session.isAvailable(key, trigger)) continue
            val label = session.dragActionLabel(key, trigger)
            val action = AccessibilityNodeInfoCompat.AccessibilityActionCompat(id, label)
            ViewCompat.replaceAccessibilityAction(view, action, label) { _, _ ->
                isCurrent() && view.isAttachedToWindow && this.trigger(trigger)
            }
        }
        if (session.isAvailable(key, Trigger.LONG_PRESS)) {
            val label = session.describe(key, Trigger.LONG_PRESS)
            ViewCompat.replaceAccessibilityAction(view, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK, label) { _, _ ->
                if (isCurrent() && view.isAttachedToWindow) {
                    session.pressFeedback(key)?.haptic?.let(view::performKeyHaptic)
                    this.trigger(Trigger.LONG_PRESS)
                } else false
            }
        }
    }

    private fun continues(held: Press): Boolean {
        if (!isCurrent() || !view.isAttachedToWindow || session.activeGroup.id != held.group) return false
        val face = session.face(key)
        val timer = held.timer
        return when {
            held.dragging -> face.hasSameDragBindings(held.face)
            timer == Trigger.LONG_PRESS -> true
            timer != null -> face.bindings[timer] == held.face.bindings[timer]
            else -> face.bindings == held.face.bindings && face.stepDistancesDp == held.face.stepDistancesDp
        }
    }

    private fun begin(event: MotionEvent, index: Int): Boolean {
        if (!isCurrent() || !view.isAttachedToWindow) return false
        pressChanged(this, event.eventTime)
        // Finishing the previous touch can change the group or face that this finger starts on.
        if (!isCurrent() || !view.isAttachedToWindow || session.status(key).disabled) {
            pressChanged(this, null)
            return false
        }
        val face = session.face(key)
        view.getLocationOnScreen(location)
        val x = event.getX(index)
        val y = event.getY(index)
        val screenX = location[0] + x
        val screenY = location[1] + y
        val held = Press(event.getPointerId(index), session.activeGroup.id, face, screenX, screenY, screenX, screenY)
        press = held
        val hasSteps = face.bindings.keys.any { it.stepDirection != null }
        val hasSwipe = face.bindings.keys.any {
            it == Trigger.SWIPE_UP || it == Trigger.SWIPE_DOWN || it == Trigger.SWIPE_LEFT || it == Trigger.SWIPE_RIGHT
        }
        recognizer.down(key, face.bindings.keys, key.timing, 0f, 0f, event.eventTime, face.stepDistancesDp)
        if (hasSteps) {
            view.requestUnbufferedSteps(event)
        }
        if (hasSteps || hasSwipe) {
            // The scrolling parent can intercept a diagonal/vertical move from its horizontal component alone.
            view.parent?.requestDisallowInterceptTouchEvent(true)
        }
        view.isPressed = true
        session.pressFeedback(key)?.haptic?.let(view::performKeyHaptic)
        schedule()
        return true
    }

    override fun onTouch(ignored: View, event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) return begin(event, event.actionIndex)
        val held = press ?: return false
        if (!continues(held) || event.actionMasked == MotionEvent.ACTION_CANCEL) { cancel(); return true }
        val pointer = event.findPointerIndex(held.pointer)
        if (pointer < 0) { cancel(); return true }
        view.getLocationOnScreen(location)
        val x = event.getX(pointer)
        val y = event.getY(pointer)
        held.lastScreenX = location[0] + x
        held.lastScreenY = location[1] + y
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> if (inside(event.getX(event.actionIndex), event.getY(event.actionIndex))) {
                finish(held, x, y, event.eventTime, keepToolbar = true)
                if (!begin(event, event.actionIndex)) pressChanged(this, null)
            }
            MotionEvent.ACTION_MOVE -> {
                for (sample in 0 until event.historySize) {
                    val hx = (location[0] + event.getHistoricalX(pointer, sample) - held.originX) / density
                    val hy = (location[1] + event.getHistoricalY(pointer, sample) - held.originY) / density
                    dispatch(held, recognizer.move(hx, hy, event.getHistoricalEventTime(sample)))
                    if (press !== held) return true
                }
                dispatch(held, recognizer.move((location[0] + x - held.originX) / density, (location[1] + y - held.originY) / density, event.eventTime))
                schedule()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (event.actionIndex == pointer) finish(held, x, y, event.eventTime)
        }
        return true
    }

    private fun inside(x: Float, y: Float): Boolean = x >= 0 && x < view.width && y >= 0 && y < view.height

    private fun finish(held: Press, x: Float, y: Float, time: Long, keepToolbar: Boolean = false) {
        if (continues(held)) {
            val screenX = location[0] + x
            val screenY = location[1] + y
            val dx = (screenX - held.originX) / density
            val dy = (screenY - held.originY) / density
            val inside = inside(x, y)
            val out = recognizer.up(dx, dy, time, inside)
            if (out is GestureRecognizer.Output.ReleasedAt) {
                held.openedPopup?.let { finishPopup(it, screenX, screenY, inside || hypot(dx, dy) <= key.timing.touchSlopDp) }
            } else dispatch(held, out)
        }
        cancel(keepToolbar)
    }

    internal fun finishFromOtherSurface(time: Long, pointerOnScreen: (Int) -> Pair<Float, Float>?) {
        val held = press ?: return
        val (x, y) = pointerOnScreen(held.pointer) ?: (held.lastScreenX to held.lastScreenY)
        view.getLocationOnScreen(location)
        finish(held, x - location[0], y - location[1], time)
    }

    private fun dispatch(held: Press, out: GestureRecognizer.Output) {
        when (out) {
            is GestureRecognizer.Output.Fire -> {
                if (out.trigger == Trigger.TAP) view.performClick() else trigger(out.trigger)
                if (out.trigger == Trigger.LONG_PRESS || out.trigger == Trigger.REPEAT) {
                    held.timer = out.trigger
                    held.face = session.face(key)
                }
                if (out.trigger == Trigger.LONG_PRESS && key.feedback.haptic)
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
            is GestureRecognizer.Output.DragSteps -> {
                held.dragging = true
                repeat(out.count) {
                    if (press !== held || !continues(held)) { cancel(); return }
                    if (!trigger(out.trigger, stepped = true)) return
                }
            }
            else -> Unit
        }
    }

    private fun trigger(trigger: Trigger, stepped: Boolean = false): Boolean {
        val effect = session.face(key).bindings[trigger]?.let(session.bundle.effects::get)
        val handled = if (stepped) session.triggerDragStep(key, trigger) else session.trigger(key, trigger)
        if (handled && effect is Effect.ShowPopup && session.state.popupGroupId == effect.groupId) {
            press?.openedPopup = effect.groupId
            popupOpened(view, key.buttonId)
        }
        return handled
    }

    private fun schedule() {
        view.removeCallbacks(tick)
        if (press != null) recognizer.nextDeadline()?.let { view.postDelayed(tick, (it - SystemClock.uptimeMillis()).coerceAtLeast(0)) }
    }

    internal fun cancel(keepToolbar: Boolean = false) {
        if (press == null) return
        view.removeCallbacks(tick)
        recognizer.cancel()
        press = null
        view.isPressed = false
        view.parent?.requestDisallowInterceptTouchEvent(false)
        if (!keepToolbar) pressChanged(this, null)
    }

    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) = cancel()
}
