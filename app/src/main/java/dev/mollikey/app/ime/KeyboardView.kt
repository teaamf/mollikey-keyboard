package dev.mollikey.app.ime

import kotlin.math.ceil
import kotlin.math.hypot
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.graphics.toColorInt
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import dev.mollikey.app.Readiness
import dev.mollikey.app.VariantBridge
import dev.mollikey.app.data.Repository
import dev.mollikey.core.model.TextDirection
import dev.mollikey.core.compile.CompiledGroup
import dev.mollikey.core.compile.CompiledKey
import dev.mollikey.core.compile.KeyFace
import dev.mollikey.core.model.HorizontalDirection
import dev.mollikey.core.model.Trigger
import dev.mollikey.core.resolve.Style
import dev.mollikey.core.runtime.GestureRecognizer
import dev.mollikey.core.runtime.KeyboardSession

/**
 * Renders the compiled keyboard and turns touches into triggers. The same view is used by the IME and by the
 * authoring preview, so the preview shows exactly what the IME will show (UP199 / D20).
 * Geometry comes only from Layout and Placement; appearance only from the resolved Style (STYLE-003).
 */
@SuppressLint("ViewConstructor")
class KeyboardView(context: Context, private val repo: Repository? = null) : View(context) {
    var session: KeyboardSession? = null
        set(value) {
            if (value !== field) {
                recognizer?.let(::cancelGesture)
                value?.onChange { if (session === value) refresh() }
                recognizer = value?.let { GestureRecognizer() }
            }
            field = value; refresh()
        }

    /** Authoring mode: when set, a tap selects a key (outlined) instead of pressing it. */
    var onKeySelected: ((CompiledKey) -> Unit)? = null
    internal var finishToolbarTouch: ((Long) -> Unit)? = null
    var onHeadroomRequested: ((px: Int) -> Unit)? = null
    var availableTopRoomPx: Float = 0f
    private val maxPopupHeadroomPx get() = 72f * density
    var selectedKey: CompiledKey? = null
        set(value) { field = value; invalidate() }
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.YELLOW }

    private val density = resources.displayMetrics.density
    private fun sp(value: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
    private var recognizer: GestureRecognizer? = null
    private var pressed: CompiledKey? = null
    private var pressedInPopup = false
    private var pressInside = true
    private data class DragContext(
        val group: String, val popup: String?, val popupAnchor: String?, val face: KeyFace,
        var dismissPopupOnEnd: Boolean = false,
        var dragging: Boolean = false,
        val timedTrigger: Trigger? = null,
    )
    private var dragContext: DragContext? = null
    /**
     * Where the current gesture went down, in screen coordinates. "Released in place" is decided from the finger's
     * own movement, not from the anchor's rectangle at release time: the view can shift under a still finger (insets
     * changes after the IME is shown), which made a stationary release land on an overlapping pop-up key.
     */
    private var downOnScreen: Pair<Float, Float>? = null

    private fun onScreen(x: Float, y: Float): Pair<Float, Float> { val loc = IntArray(2); getLocationOnScreen(loc); return loc[0] + x to loc[1] + y }
    private var popupHover: CompiledKey? = null
    private data class ToolbarPopupAnchor(val groupId: String, val buttonId: String, val bounds: RectF)
    private var toolbarPopupAnchor: ToolbarPopupAnchor? = null
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val popupBounds = RectF()
    private val a11y = KeyAccessibility()

    /** [touch] is [rect] grown to the middle of the gaps around it (and to the edge), so no tap between keys is lost. */
    private data class Laid(val key: CompiledKey, val rect: RectF, val popup: Boolean, val touch: RectF = rect)
    private data class LayoutContext(val session: KeyboardSession, val group: String, val popup: String?, val anchor: String?)
    private var laid: List<Laid> = emptyList()
    private var a11yLaid: List<Laid> = emptyList()
    private var laidContext: LayoutContext? = null

    private fun KeyboardSession.layoutContext() = LayoutContext(this, activeGroup.id, state.popupGroupId, state.popupAnchor)

    init {
        ViewCompat.setAccessibilityDelegate(this, a11y)
        isFocusable = false
    }

    private fun refresh() {
        val state = session?.state
        toolbarPopupAnchor = toolbarPopupAnchor?.takeIf { state != null && it.groupId == state.popupGroupId && it.buttonId == state.popupAnchor }
        requestLayout(); invalidate(); a11y.invalidateRoot()
    }

    /** Resolved app → keyboard → group (D62); picture groups get their own taller default in core. */
    private fun rowHeightPx(g: CompiledGroup): Float = g.rowHeightDp * density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val g = session?.activeGroup
        val h = if (g == null) (dev.mollikey.core.resolve.KeyHeightResolver.DEFAULT_DP * 4 * density).toInt()
        else (g.padding * 2 * density + g.rows * rowHeightPx(g) + (g.rows - 1) * g.verticalGap * density).toInt()
        setMeasuredDimension(w, h)
    }

    /** Only the IME's own view reports IME readiness; the authoring app's preview shares the process but not the timeline. */
    var reportsImeReadiness = false

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        layoutKeys()
        if (reportsImeReadiness && laid.isNotEmpty() && !Readiness.reached("IME_KEYS_LAID_OUT")) {
            Readiness.mark("IME_KEYS_LAID_OUT")
            if (VariantBridge.ACTIVE) {
                post { VariantBridge.onImeLaidOut(this, context) }
            }
        }
    }

    private fun layoutKeys() {
        val s = session
        laidContext = s?.layoutContext()
        if (s == null) {
            laid = emptyList()
            a11yLaid = emptyList()
            popupBounds.setEmpty()
            onHeadroomRequested?.invoke(0)
            return
        }
        val g = s.activeGroup
        val main = place(g, RectF(0f, 0f, width.toFloat(), height.toFloat()), rowHeightPx(g), popup = false)
        val pg = s.popupGroup
        var requestedHeadroom = previewHeadroomPx()
        val popup = if (pg == null) {
            onHeadroomRequested?.invoke(requestedHeadroom)
            emptyList()
        } else {
            val fromToolbar = toolbarPopupAnchor != null
            val anchor = toolbarPopupAnchor?.bounds
                ?: main.firstOrNull { it.key.buttonId == s.state.popupAnchor }?.rect
                ?: RectF(0f, -rowHeightPx(g), width / 2f, 0f)
            val itemW = maxOf(anchor.width(), 34f * density)
            val itemH = maxOf(anchor.height(), 48f * density)
            val pad = pg.padding * density
            val rawPw = pg.popupWidth(itemW, density)
            val pw = if (width > 0) rawPw.coerceAtMost(width.toFloat()) else rawPw
            val ph = pg.rows * itemH + (pg.rows - 1) * pg.verticalGap * density + pad * 2
            val left = (anchor.centerX() - pw / 2).coerceIn(0f, (width - pw).coerceAtLeast(0f))
            // Above the anchor if it fits within headroom, otherwise below/overlapping it: the popup must never
            // cover its own anchor unless too tall to fit above, in which case anchor wins on release-in-place.
            val top = if (fromToolbar) {
                onHeadroomRequested?.invoke(requestedHeadroom)
                minOf(anchor.bottom, height - ph)
            } else {
                val desiredRoom = minOf(maxOf(0f, ph - anchor.top), maxPopupHeadroomPx)
                requestedHeadroom = maxOf(requestedHeadroom, ceil(desiredRoom.toDouble()).toInt())
                onHeadroomRequested?.invoke(requestedHeadroom)
                val effectiveRoom = maxOf(this.top.toFloat(), availableTopRoomPx)
                if (anchor.top + effectiveRoom - ph >= 0f) anchor.top - ph else minOf(anchor.bottom, height - ph)
            }
            place(pg, RectF(left, top, left + pw, top + ph), itemH, popup = true)
        }
        if (popup.isNotEmpty()) {
            (parent as? ViewGroup)?.let { it.clipChildren = false; it.clipToPadding = false }
            val pad = pg!!.padding * density
            popupBounds.set(
                popup.minOf { it.rect.left } - pad,
                popup.minOf { it.rect.top } - pad,
                popup.maxOf { it.rect.right } + pad,
                popup.maxOf { it.rect.bottom } + pad,
            )
            val occludedCheckBox = RectF(popupBounds).apply { inset(1f, 1f) }
            a11yLaid = popup + main.filterNot {
                occludedCheckBox.width() > 0f && occludedCheckBox.height() > 0f && RectF.intersects(it.rect, occludedCheckBox)
            }
        } else {
            popupBounds.setEmpty()
            a11yLaid = main
        }
        laid = popup + main
    }

    internal fun hitsPopupAt(x: Float, y: Float): Boolean =
        popupBounds.width() > 0f && popupBounds.height() > 0f &&
            (popupBounds.contains(x, y) || hit(x, y, popupOnly = true) != null)

    internal fun recordToolbarPopupAnchor(source: View, buttonId: String) {
        val state = session?.state ?: return
        val groupId = state.popupGroupId ?: return
        if (state.popupAnchor != buttonId) return
        val chip = IntArray(2).also(source::getLocationOnScreen)
        val grid = IntArray(2).also(::getLocationOnScreen)
        val x = (chip[0] - grid[0]).toFloat()
        val y = (chip[1] - grid[1]).toFloat()
        toolbarPopupAnchor = ToolbarPopupAnchor(groupId, buttonId, RectF(x, y, x + source.width, y + source.height))
        refresh()
    }

    internal fun finishToolbarPopup(groupId: String, screenX: Float, screenY: Float, stayed: Boolean) {
        val s = session ?: return
        if (stayed || s.state.popupGroupId != groupId || toolbarPopupAnchor?.groupId != groupId) return
        layoutKeys()
        val grid = IntArray(2).also(::getLocationOnScreen)
        val key = hit(screenX - grid[0], screenY - grid[1], popupOnly = true)?.key
        if (key != null) s.trigger(key, Trigger.TAP) else s.closePopup()
    }

    private fun place(g: CompiledGroup, box: RectF, rowH: Float, popup: Boolean): List<Laid> {
        val pad = g.padding * density; val hg = g.horizontalGap * density; val vg = g.verticalGap * density
        val colW = (box.width() - pad * 2 - (g.columns - 1) * hg) / g.columns
        return g.keys.map { k ->
            val col = if (g.direction == HorizontalDirection.RTL) g.columns - k.column - k.columnSpan else k.column
            val l = box.left + pad + col * (colW + hg)
            val t = box.top + pad + k.row * (rowH + vg)
            val r = RectF(l, t, l + k.columnSpan * colW + (k.columnSpan - 1) * hg, t + k.rowSpan * rowH + (k.rowSpan - 1) * vg)
            val touch = RectF(if (col == 0) box.left else r.left - hg / 2, if (k.row == 0) box.top else r.top - vg / 2,
                if (col + k.columnSpan >= g.columns) box.right else r.right + hg / 2, if (k.row + k.rowSpan >= g.rows) box.bottom else r.bottom + vg / 2)
            Laid(k, r, popup, touch)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val s = session ?: return
        // Paint only this view's bounds: drawColor fills the whole clip, which hosts such as Compose do not limit to the view.
        keyPaint.color = color(s.activeGroup.surface.background)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), keyPaint)
        for (l in laid.filter { !it.popup }) drawKey(canvas, s, l)
        val popupKeys = laid.filter { it.popup }
        if (popupKeys.isNotEmpty()) {
            hidePreview()   // a long-press pop-up replaces the preview
            val pg = s.popupGroup!!
            val r = popupBounds.apply { set(popupKeys.minOf { it.rect.left }, popupKeys.minOf { it.rect.top }, popupKeys.maxOf { it.rect.right }, popupKeys.maxOf { it.rect.bottom }) }
            val pad = pg.padding * density
            r.inset(-pad, -pad)
            keyPaint.color = color(pg.popupSurface.background); keyPaint.setShadowLayer(8 * density, 0f, 2 * density, 0x66000000)
            canvas.drawRoundRect(r, 12 * density, 12 * density, keyPaint); keyPaint.clearShadowLayer()
            for (l in popupKeys) drawKey(canvas, s, l)
        }
        drawPreview(canvas, s)
    }

    private fun drawKey(canvas: Canvas, s: KeyboardSession, l: Laid) {
        val face = s.face(l.key)
        val isPressed = (l.key == pressed && l.popup == pressedInPopup && (l.popup || pressInside)) || l.key == popupHover
        val status = s.status(l.key)
        val st: Style = when {
            status.disabled -> face.disabledStyle
            isPressed && l.key.feedback.pressHighlight -> face.pressedStyle
            status.selected -> face.selectedStyle
            else -> face.style
        }
        val r = RectF(l.rect)
        // A disabled key is also dimmed, so "unavailable" never depends on the theme's colours alone.
        val layer = if (status.disabled) canvas.saveLayerAlpha(r, DISABLED_ALPHA) else -1
        val radius = (st.cornerRadiusDp * density).coerceIn(0f, minOf(r.width(), r.height()) / 2f)
        val strokePx = if (st.borderWidthDp > 0f) st.borderWidthDp * density else 0f
        val inset = strokePx / 2f
        val br = RectF(r).apply { if (strokePx > 0f) inset(inset, inset) }
        val borderRadius = (radius - inset).coerceAtLeast(0f)
        val borderArgb = color(st.borderColor)
        keyPaint.color = color(st.background)
        if (strokePx > 0f && (borderArgb ushr 24) == 0xff) {
            canvas.drawRoundRect(br, borderRadius, borderRadius, keyPaint)
        } else {
            canvas.drawRoundRect(r, radius, radius, keyPaint)
        }
        if (strokePx > 0f) {
            borderPaint.color = borderArgb; borderPaint.strokeWidth = strokePx
            canvas.drawRoundRect(br, borderRadius, borderRadius, borderPaint)
        }
        if (l.key == selectedKey && !l.popup) {
            selectionPaint.strokeWidth = 3 * density
            val sr = RectF(r); sr.inset(-1.5f * density, -1.5f * density)
            val selRadius = if (radius > 0f) radius + 1.5f * density else 0f
            canvas.drawRoundRect(sr, selRadius, selRadius, selectionPaint)
        }
        val p = face.presentation
        val inner = RectF(r); val padPx = st.paddingDp * density; inner.inset(padPx, padPx)
        val imageId = p.imageAssetId ?: p.iconAssetId
        val bmp = imageId?.let { id -> s.bundleAsset(id)?.let { repo?.bitmap(it) } }
        textPaint.color = color(st.foreground)
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, if (st.fontWeight >= 600) Typeface.BOLD else Typeface.NORMAL)
        textPaint.textSize = sp(st.fontSizeSp)
        val label = p.text
        // A symbol (D54) is drawn in the text colour at the text's size, instead of the words.
        val symbol = if (bmp == null) dev.mollikey.app.ui.SymbolIcons.drawable(p.symbol, textPaint.color, s.textDirection == TextDirection.RTL) else null
        if (symbol != null) {
            val side = minOf(textPaint.textSize * 1.4f, inner.width(), inner.height())
            symbol.setBounds((inner.centerX() - side / 2).toInt(), (inner.centerY() - side / 2).toInt(), (inner.centerX() + side / 2).toInt(), (inner.centerY() + side / 2).toInt())
            symbol.draw(canvas)
        } else if (bmp != null) {
            val textH = if (label.isNullOrEmpty()) 0f else textPaint.textSize * 1.3f
            val avail = RectF(inner.left, inner.top, inner.right, inner.bottom - textH)
            val scale = minOf(avail.width() / bmp.width, avail.height() / bmp.height)
            val w = bmp.width * scale; val h = bmp.height * scale
            val dst = RectF(avail.centerX() - w / 2, avail.centerY() - h / 2, avail.centerX() + w / 2, avail.centerY() + h / 2)
            canvas.drawBitmap(bmp, null, dst, null)
            if (!label.isNullOrEmpty()) drawLabel(canvas, label, inner.centerX(), inner.bottom - textPaint.descent(), inner.width())
        } else if (!label.isNullOrEmpty()) {
            val y = inner.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
            drawLabel(canvas, label, inner.centerX(), y, inner.width())
        }
        if (layer >= 0) canvas.restoreToCount(layer)
    }

    /**
     * Draws a label that fits its key: first shrink the text (down to [MIN_TEXT_SCALE] of the styled size), and only then
     * ellipsize. Short labels such as "?123" or a single emoji must never be truncated or disappear on narrow keys.
     */
    private fun drawLabel(canvas: Canvas, label: String, x: Float, y: Float, maxW: Float) {
        val styled = textPaint.textSize
        val width = textPaint.measureText(label)
        val minScale = if (label.codePointCount(0, label.length) <= 5) SHORT_LABEL_MIN_TEXT_SCALE else MIN_TEXT_SCALE
        if (width > maxW && width > 0f) textPaint.textSize = styled * maxOf(minScale, maxW / width)
        val fitted = if (textPaint.measureText(label) <= maxW) label
            else TextUtils.ellipsize(label, textPaint, maxW, TextUtils.TruncateAt.END).toString().ifEmpty { label }
        canvas.drawText(fitted, x, y, textPaint)
        textPaint.textSize = styled
    }

    private companion object {
        const val MIN_TEXT_SCALE = 0.55f
        const val SHORT_LABEL_MIN_TEXT_SCALE = 0.35f
        const val DISABLED_ALPHA = 110
        const val ROLLOVER_DEADZONE_DP = 4f
    }

    // --- Touch ------------------------------------------------------------------------------------------------------

    private fun hit(x: Float, y: Float, popupOnly: Boolean = false): Laid? =
        laid.firstOrNull { (!popupOnly || it.popup) && it.rect.contains(x, y) }
            ?: laid.firstOrNull { (!popupOnly || it.popup) && it.touch.contains(x, y) }

    /** Drives time-based triggers (LONG_PRESS, REPEAT): fires what is due, then waits for the next deadline. */
    private val tickRunnable = object : Runnable {
        override fun run() {
            val s = session ?: return; val k = pressed ?: return; val rec = recognizer ?: return
            if (!continues(s, k)) { cancelGesture(rec); return }
            val out = rec.tick(SystemClock.uptimeMillis())
            if (out is GestureRecognizer.Output.Fire) fireTimed(s, k, out.trigger)
            schedule(rec)
        }
    }

    private fun fireTimed(s: KeyboardSession, key: CompiledKey, trigger: Trigger) {
        s.trigger(key, trigger)
        dragContext = dragContext?.let { context ->
            // A winning timer can consume a one-shot state. A hold can also open a popup for release.
            if (trigger == Trigger.LONG_PRESS)
                context.copy(popup = s.state.popupGroupId, popupAnchor = s.state.popupAnchor, face = s.face(key), timedTrigger = trigger)
            else context.copy(face = s.face(key), timedTrigger = trigger)
        }
        if (trigger == Trigger.LONG_PRESS && key.feedback.haptic) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    private fun schedule(rec: GestureRecognizer) {
        removeCallbacks(tickRunnable)
        rec.nextDeadline()?.let { postDelayed(tickRunnable, (it - SystemClock.uptimeMillis()).coerceAtLeast(0)) }
    }

    /** Pointer that owns the current gesture; -1 when none. */
    private var activePointer = -1
    private var lastPointerOnScreen: Pair<Float, Float>? = null

    /**
     * Rollover typing: a new finger finishes the previous finger's gesture (as a release where that finger is now)
     * and starts its own, so overlapping two-thumb touches never lose a keystroke.
     */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN && reportsImeReadiness) Readiness.mark("IME_FIRST_POINTER")
        val s = session ?: return false
        val rec = recognizer ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                finishToolbarTouch?.invoke(e.eventTime)
                if (activePointer != -1) {
                    val i = e.findPointerIndex(activePointer)
                    if (i >= 0) release(s, rec, e.getX(i), e.getY(i), e.eventTime) else cancelGesture(rec)
                }
                val i = e.actionIndex
                val activeSession = session ?: return true
                val activeRecognizer = recognizer ?: return true
                start(activeSession, activeRecognizer, e.getPointerId(i), e.getX(i), e.getY(i), e.eventTime)
                if (dragContext != null) requestUnbufferedSteps(e)
            }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(activePointer)
                if (i >= 0) {
                    val x = e.getX(i); val y = e.getY(i)
                    lastPointerOnScreen = onScreen(x, y)
                    // Batched historical samples matter for a drag that changes direction between callbacks.
                    if (dragContext != null) for (sample in 0 until e.historySize) {
                        move(s, rec, e.getHistoricalX(i, sample), e.getHistoricalY(i, sample), e.getHistoricalEventTime(sample))
                        if (activePointer == -1) break
                    }
                    if (activePointer != -1) move(s, rec, x, y, e.eventTime)
                    if (pressed != null && !pressedInPopup && s.popupGroup == null && dragContext == null) {
                        val pressedLaid = laid.firstOrNull { it.key == pressed && !it.popup }
                        val nowInside = pressedLaid != null && isInsideWithDeadzone(pressedLaid, x, y)
                        if (nowInside != pressInside) {
                            pressInside = nowInside
                            if (!nowInside) hidePreview() else showPreview(s, pressedLaid)
                            invalidate()
                        }
                    }
                    if (s.popupGroup != null && !pressedInPopup) {
                        val over = hit(x, y, popupOnly = true)?.key
                        if (over != popupHover) {
                            val current = popupHover?.let { cur -> laid.firstOrNull { it.popup && it.key == cur } }
                            val switch = current == null || over == null || run {
                                val margin = minOf(ROLLOVER_DEADZONE_DP * density, current.rect.width() * 0.25f, current.rect.height() * 0.25f)
                                val leftCurrent = x < current.touch.left - margin || x > current.touch.right + margin ||
                                    y < current.touch.top - margin || y > current.touch.bottom + margin
                                val enteredOver = laid.firstOrNull { it.popup && it.key == over }?.rect?.let { r ->
                                    x >= r.left + margin && x <= r.right - margin && y >= r.top + margin && y <= r.bottom - margin
                                } ?: false
                                leftCurrent || enteredOver
                            }
                            if (switch) { popupHover = over; invalidate() }
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = e.actionIndex
                if (e.getPointerId(i) == activePointer) release(s, rec, e.getX(i), e.getY(i), e.eventTime)
            }
            MotionEvent.ACTION_CANCEL -> cancelGesture(rec)
        }
        if (VariantBridge.ACTIVE) {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) VariantBridge.recordTouchDown(this)
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) VariantBridge.recordTouchEnd(this)
        }
        return true
    }

    internal fun finishFromOtherSurface(time: Long, pointerOnScreen: (Int) -> Pair<Float, Float>?) {
        val activeSession = session ?: return
        val activeRecognizer = recognizer ?: return
        if (activePointer == -1) return
        val (x, y) = pointerOnScreen(activePointer) ?: lastPointerOnScreen ?: return
        val (originX, originY) = onScreen(0f, 0f)
        release(activeSession, activeRecognizer, x - originX, y - originY, time)
    }

    private fun start(s: KeyboardSession, rec: GestureRecognizer, pointer: Int, x: Float, y: Float, time: Long) {
        // Rollover may change the group or popup before Android draws its new keys.
        if (laidContext != s.layoutContext()) return
        val l = hit(x, y)
        onKeySelected?.let { select -> if (l != null) { selectedKey = l.key; select(l.key) }; return }
        if (s.popupGroup != null && (l == null || !l.popup)) s.closePopup()
        if (l == null) return
        // A key none of whose actions can run now gives no press, feedback or gesture (FEATURES §34); the session
        // only explains the refusal.
        if (s.status(l.key).disabled) { s.trigger(l.key, Trigger.TAP); return }
        activePointer = pointer
        pressed = l.key; pressedInPopup = l.popup; pressInside = true; popupHover = null; downOnScreen = onScreen(x, y)
        lastPointerOnScreen = downOnScreen
        showPreview(s, l)
        val face = s.face(l.key)
        dragContext = if (face.bindings.keys.any { it.stepDirection != null }) {
            DragContext(s.activeGroup.id, s.state.popupGroupId, s.state.popupAnchor, face)
        } else null
        val (gx, gy) = if (dragContext == null) x to y else 0f to 0f
        rec.down(l.key, face.bindings.keys, l.key.timing, gx / density, gy / density, time, face.stepDistancesDp)
        // Press feedback (D38): decided by the session, independent of what the key's action then does. Audio and
        // speech go to the platform; vibration is played here, by the view that was touched.
        s.pressFeedback(l.key)?.haptic?.let(this::performKeyHaptic)
        schedule(rec)
        invalidate()
    }

    private fun gesturePosition(x: Float, y: Float): Pair<Float, Float> {
        if (dragContext == null) return x to y
        val (originX, originY) = checkNotNull(downOnScreen)
        val (screenX, screenY) = onScreen(x, y)
        return screenX - originX to screenY - originY
    }

    private fun DragContext.samePlacement(s: KeyboardSession): Boolean =
        s.activeGroup.id == group && s.state.popupGroupId == popup && s.state.popupAnchor == popupAnchor

    private fun continues(s: KeyboardSession, key: CompiledKey): Boolean {
        val context = dragContext ?: return true
        if (!context.samePlacement(s)) return false
        val face = s.face(key)
        if (context.dragging) return face.hasSameDragBindings(context.face)
        if (context.timedTrigger == Trigger.LONG_PRESS) return true
        context.timedTrigger?.let { return face.bindings[it] == context.face.bindings[it] }
        return face.bindings == context.face.bindings && face.stepDistancesDp == context.face.stepDistancesDp
    }

    private fun move(s: KeyboardSession, rec: GestureRecognizer, x: Float, y: Float, time: Long) {
        if (dragContext == null) {
            rec.move(x / density, y / density, time)
            return
        }
        val key = pressed ?: return
        if (!continues(s, key)) { cancelGesture(rec); return }
        val (gx, gy) = gesturePosition(x, y)
        when (val out = rec.move(gx / density, gy / density, time)) {
            is GestureRecognizer.Output.DragSteps -> fireDragSteps(s, rec, out)
            is GestureRecognizer.Output.Fire -> { fireTimed(s, key, out.trigger); schedule(rec) }
            else -> Unit
        }
    }

    private fun fireDragSteps(s: KeyboardSession, rec: GestureRecognizer, steps: GestureRecognizer.Output.DragSteps) {
        val key = pressed ?: return
        val context = dragContext ?: return
        context.dragging = true
        removeCallbacks(tickRunnable)
        hidePreview()
        repeat(steps.count) {
            if (session !== s || recognizer !== rec || pressed !== key) return
            if (!continues(s, key)) { cancelGesture(rec); return }
            if (!s.triggerDragStep(key, steps.trigger)) return
            if (pressedInPopup && context.samePlacement(s)) context.dismissPopupOnEnd = true
        }
    }

    private fun isInsideWithDeadzone(l: Laid, x: Float, y: Float): Boolean {
        if (!l.popup && session?.popupGroup == null && dragContext == null) {
            val margin = minOf(ROLLOVER_DEADZONE_DP * density, l.rect.width() * 0.25f, l.rect.height() * 0.25f)
            return x >= l.touch.left - margin && x <= l.touch.right + margin &&
                y >= l.touch.top - margin && y <= l.touch.bottom + margin
        }
        return l.touch.contains(x, y)
    }

    private fun release(s: KeyboardSession, rec: GestureRecognizer, x: Float, y: Float, time: Long) {
        removeCallbacks(tickRunnable)
        val k = pressed
        if (k != null && !continues(s, k)) { cancelGesture(rec); return }
        val inside = k != null && laid.firstOrNull { it.key == k && it.popup == pressedInPopup }?.let { isInsideWithDeadzone(it, x, y) } == true
        val (gx, gy) = gesturePosition(x, y)
        when (val out = rec.up(gx / density, gy / density, time, inside)) {
            is GestureRecognizer.Output.Fire -> if (k != null) s.trigger(k, out.trigger)
            is GestureRecognizer.Output.DragSteps -> fireDragSteps(s, rec, out)
            is GestureRecognizer.Output.ReleasedAt -> {
                // INT-004: released on a popup key selects it; released on the anchor keeps the popup for tapping.
                // The anchor wins even when a popup too tall to fit above or below has to overlap it.
                val stayed = downOnScreen?.let { (dx, dy) -> val (ux, uy) = onScreen(x, y); hypot(ux - dx, uy - dy) <= k?.timing?.touchSlopDp?.times(density) ?: 0f } ?: false
                val onAnchor = (inside || stayed) && !pressedInPopup
                val target = if (onAnchor) null else hit(x, y, popupOnly = true)?.key
                if (target != null) s.trigger(target, Trigger.TAP)
                else if (!onAnchor) s.closePopup()   // released in place (or on the anchor) keeps the pop-up for tapping
            }
            else -> Unit
        }
        clearPress()
    }

    private fun cancelGesture(rec: GestureRecognizer) {
        removeCallbacks(tickRunnable); rec.cancel(); clearPress()
    }

    private fun clearPress() {
        val context = dragContext
        activePointer = -1; pressed = null; pressInside = true; popupHover = null; dragContext = null; hidePreview(); invalidate()
        lastPointerOnScreen = null
        session?.let { if (context?.dismissPopupOnEnd == true && context.samePlacement(it)) it.closePopup() }
    }

    /** Delayed gestures and double taps belong to the editor in which they began. */
    internal fun resetFieldGestures() {
        val current = recognizer ?: return
        cancelGesture(current)
        recognizer = GestureRecognizer()
    }

    // --- Key preview (D66) ------------------------------------------------------------------------------------------

    /**
     * The pressed key, magnified above the finger. Drawn by this view above its own top edge, over the bar (the input
     * root doesn't clip its children), inside the keyboard's window: a separate pop-up window is not drawn on some
     * phones (MIUI showed it as present but never drew it). Moved down if there is no room above.
     */
    private var previewKey: Laid? = null
    private var previewLabel: String? = null

    private fun previewHeadroomPx(): Int {
        val l = previewKey ?: return 0
        val h = maxOf(l.rect.height() * 1.45f, 48f * density)
        val clearance = 4f * density
        val desired = maxOf(0f, h + clearance - l.rect.top)
        return ceil(minOf(desired, maxPopupHeadroomPx).toDouble()).toInt()
    }

    /** Only when the app's setting is on, never in a sensitive field, and only for short labels (a letter, a symbol). */
    private fun showPreview(s: KeyboardSession, l: Laid) {
        hidePreview(notifyHeadroom = false)
        if (!s.bundle.keyPreview || s.inSensitiveField || l.popup) {
            if (s.popupGroup == null) onHeadroomRequested?.invoke(0)
            return
        }
        val label = s.face(l.key).presentation.text?.takeIf { it.isNotBlank() && it.codePointCount(0, it.length) <= 2 } ?: run {
            if (s.popupGroup == null) onHeadroomRequested?.invoke(0)
            return
        }
        (parent as? ViewGroup)?.let { it.clipChildren = false; it.clipToPadding = false }
        previewKey = l; previewLabel = label
        onHeadroomRequested?.invoke(previewHeadroomPx())
        invalidate()
    }

    private fun hidePreview(notifyHeadroom: Boolean = true) {
        if (previewKey != null) {
            previewKey = null; previewLabel = null
            if (notifyHeadroom && session?.popupGroup == null) onHeadroomRequested?.invoke(0)
            invalidate()
        }
    }

    private fun drawPreview(canvas: Canvas, s: KeyboardSession) {
        val l = previewKey ?: return; val label = previewLabel ?: return
        val st = s.face(l.key).style
        val w = maxOf(l.rect.width() * 1.3f, 48 * density); val h = maxOf(l.rect.height() * 1.45f, 48 * density)
        val clearance = 4f * density
        val room = maxOf(top.toFloat(), availableTopRoomPx)   // what lies above this view in the input root (bar + headroom)
        val pt = maxOf(l.rect.top - clearance - h, -room)
        val left = (l.rect.centerX() - w / 2).coerceIn(0f, maxOf(0f, width - w))
        val r = RectF(left, pt, left + w, pt + h)
        keyPaint.color = color(st.background); keyPaint.setShadowLayer(6 * density, 0f, 2 * density, 0x66000000)
        canvas.drawRoundRect(r, 10 * density, 10 * density, keyPaint); keyPaint.clearShadowLayer()
        val tp = TextPaint(textPaint).apply { color = color(st.foreground); textSize = sp(st.fontSizeSp * 1.6f); textAlign = Paint.Align.CENTER }
        canvas.drawText(label, r.centerX(), r.centerY() - (tp.descent() + tp.ascent()) / 2, tp)
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean = a11y.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    init {
        if (VariantBridge.ACTIVE && !isInEditMode) {
            VariantBridge.attachKeyboardView(
                this,
                VariantBridge.KeyboardViewProbe(
                    keyCenterOnScreen = { label ->
                        val s = session ?: return@KeyboardViewProbe null
                        val l = laid.firstOrNull { val p = s.face(it.key).presentation; p.text == label || p.contentDescription == label } ?: return@KeyboardViewProbe null
                        val loc = IntArray(2); getLocationOnScreen(loc)
                        loc[0] + l.rect.centerX() to loc[1] + l.rect.centerY()
                    },
                    keyBounds = { label ->
                        val s = session ?: return@KeyboardViewProbe null
                        laid.firstOrNull { !it.popup && s.face(it.key).presentation.let { p -> p.text == label || p.contentDescription == label } }?.rect?.let(::RectF)
                    },
                    previewLabel = { previewLabel },
                ),
            )
        }
    }

    private fun color(hex: String): Int = try { hex.toColorInt() } catch (e: IllegalArgumentException) { Color.MAGENTA }

    // --- Accessibility (A11Y-001/002): every key is a virtual view with a label and actions ---------------------------

    private inner class KeyAccessibility : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float): Int {
            val i = a11yLaid.indexOfFirst { it.rect.contains(x, y) }.takeIf { it >= 0 }
                ?: a11yLaid.indexOfFirst { it.touch.contains(x, y) }
            return if (i >= 0) i else INVALID_ID
        }

        override fun getVisibleVirtualViews(ids: MutableList<Int>) { a11yLaid.indices.forEach { ids += it } }

        override fun onPopulateNodeForHost(node: AccessibilityNodeInfoCompat) {
            val s = session ?: return
            val rows = maxOf(s.activeGroup.rows, s.popupGroup?.rows ?: 0)
            val cols = maxOf(s.activeGroup.columns, s.popupGroup?.columns ?: 0)
            node.setCollectionInfo(
                AccessibilityNodeInfoCompat.CollectionInfoCompat.Builder()
                    .setRowCount(rows)
                    .setColumnCount(cols)
                    .setHierarchical(false)
                    .setSelectionMode(AccessibilityNodeInfoCompat.CollectionInfoCompat.SELECTION_MODE_NONE)
                    .build(),
            )
        }

        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            val s = session; val l = a11yLaid.getOrNull(id)
            if (s == null || l == null) { node.contentDescription = ""; setBoundsInScreenFromBoundsInParent(node, Rect()); return }
            node.contentDescription = s.spokenLabel(l.key) ?: ""
            node.className = "android.widget.Button"
            val r = Rect(); l.touch.roundOut(r); setBoundsInScreenFromBoundsInParent(node, r)
            val status = s.status(l.key)
            node.isEnabled = !status.disabled
            node.isSelected = status.selected
            val g = if (l.popup) (s.popupGroup ?: s.activeGroup) else s.activeGroup
            val col = if (g.direction == HorizontalDirection.RTL) g.columns - l.key.column - l.key.columnSpan else l.key.column
            node.setCollectionItemInfo(
                AccessibilityNodeInfoCompat.CollectionItemInfoCompat.Builder()
                    .setRowIndex(l.key.row)
                    .setRowSpan(l.key.rowSpan)
                    .setColumnIndex(col.coerceAtLeast(0))
                    .setColumnSpan(l.key.columnSpan)
                    .setSelected(status.selected)
                    .build(),
            )
            // Binding level: offer each action only while it can run, labelled with what it does, so a key whose tap
            // is unavailable still exposes its long-press as a meaningful alternative (STYLE-006).
            if (Trigger.TAP in status.availableTriggers)
                node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_CLICK, s.describe(l.key, Trigger.TAP)))
            if (Trigger.LONG_PRESS in status.availableTriggers)
                node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_LONG_CLICK, s.describe(l.key, Trigger.LONG_PRESS)))
            for ((action, trigger) in steppedDragActions) {
                if (trigger in status.availableTriggers)
                    node.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(action, s.dragActionLabel(l.key, trigger)))
            }
        }

        override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean {
            val s = session ?: return false; val l = a11yLaid.getOrNull(id) ?: return false
            val trig = when (action) {
                AccessibilityNodeInfoCompat.ACTION_CLICK -> Trigger.TAP
                AccessibilityNodeInfoCompat.ACTION_LONG_CLICK -> Trigger.LONG_PRESS
                else -> steppedDragActions[action] ?: return false
            }
            if (s.popupGroup != null && !l.popup) s.closePopup()
            val cue = if (s.isAvailable(l.key, trig)) s.pressFeedback(l.key) else null
            val ok = s.trigger(l.key, trig)
            if (ok) {
                cue?.haptic?.let(::performKeyHaptic)
                sendEventForVirtualView(id, android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED)
            }
            return ok
        }
    }
}

/** Looks up an asset in the session's bundle. */
fun KeyboardSession.bundleAsset(id: String) = bundle.assets[id]
