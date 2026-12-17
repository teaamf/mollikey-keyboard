package dev.mollikey.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddLink
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.SettingsBackupRestore
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.edit.CreationFlows
import dev.mollikey.core.edit.Copying
import dev.mollikey.core.edit.Deleting
import dev.mollikey.core.edit.Describe
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import dev.mollikey.core.edit.FeedbackUsage
import dev.mollikey.core.edit.FeedbackUser
import dev.mollikey.core.edit.StyleUsage
import dev.mollikey.core.edit.StyleUser
import dev.mollikey.core.edit.TimingTarget
import dev.mollikey.core.model.Binding
import dev.mollikey.core.model.Effect
import dev.mollikey.core.model.FeedbackProfile
import dev.mollikey.core.model.Group
import dev.mollikey.core.model.GroupVariant
import dev.mollikey.core.model.Kind
import dev.mollikey.core.model.Layout
import dev.mollikey.core.model.Placement
import dev.mollikey.core.model.StyleProperties
import dev.mollikey.core.model.Trigger
import dev.mollikey.core.model.VariantOverride
import dev.mollikey.core.model.Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Grid columns follow the authored layout; gestures and named controls use physical directions. */
private fun columnStepToRight(layout: Layout) =
    if (layout.horizontalDirection == dev.mollikey.core.model.HorizontalDirection.RTL) -1 else 1

/** Width requests use half-column numerators, so a coarse grid can refine atomically on release. */
private fun widthStepHalfColumns(layout: Layout, group: Group) =
    dev.mollikey.core.edit.KeyWidthEditing.stepInHalfColumns(layout, group)
private fun minimumWidth(layout: Layout, p: Placement) = dev.mollikey.core.edit.KeyWidthEditing.minimum(layout, p)

/**
 * The group's grid as an editing surface: every key where it sits, every empty cell a "+" that adds a key there.
 * Structure, not looks: the real rendering is one tap away ("Try it").
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GroupGrid(ws: Workspace, group: Group, layout: Layout, selected: Pair<Int, Int>?, onEmpty: ((Int, Int) -> Unit)?, onKey: (Placement) -> Unit,
                       onMove: ((Placement, Int, Int) -> Unit)? = null, onResizeHalfColumns: ((Placement, Int, Int) -> Unit)? = null,
                       flash: Set<Pair<Int, Int>> = emptySet(), preview: ((Placement, Int, Int) -> List<Placement>?)? = null,
                       onMore: ((Placement) -> Unit)? = null, enabled: Boolean = true, selection: Set<Placement>? = null) {
    val inherited = LocalViewConfiguration.current
    val faceDirection = LocalLayoutDirection.current
    val horizontal = columnStepToRight(layout)
    val mapTargets = remember(inherited) { object : ViewConfiguration by inherited {
        override val minimumTouchTargetSize = DpSize(48.dp, 48.dp)
    } }
    CompositionLocalProvider(LocalViewConfiguration provides mapTargets,
        LocalLayoutDirection provides if (horizontal < 0) LayoutDirection.Rtl else LayoutDirection.Ltr) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val unitCols = dev.mollikey.core.edit.KeyWidthEditing.unit(layout).coerceAtLeast(1)
        val minKeyCols = group.placements.minOfOrNull { it.columnSpan }?.coerceAtLeast(1) ?: unitCols
        val minInteractiveCols = minOf(unitCols, minKeyCols).coerceAtLeast(1)
        val maxColsRaw = (maxWidth / (48.dp / minInteractiveCols)).toInt().coerceAtLeast(minInteractiveCols * 2)
        val maxColsPerPage = if (minInteractiveCols >= 2 && maxColsRaw > 4 && maxColsRaw % 2 != 0) maxColsRaw - 1 else maxColsRaw
        val windows = remember(layout.columns, maxColsPerPage, minInteractiveCols) {
            if (layout.columns <= maxColsPerPage) listOf(0 until layout.columns)
            else buildList {
                val step = (maxColsPerPage - minInteractiveCols).coerceAtLeast(1)
                var start = 0
                while (start + maxColsPerPage < layout.columns) {
                    add(start until (start + maxColsPerPage))
                    start += step
                }
                add((layout.columns - maxColsPerPage).coerceAtLeast(0) until layout.columns)
            }.distinct()
        }
        var page by remember(group.id, windows.size) { mutableIntStateOf(0) }
        val activePage = page.coerceIn(0, (windows.size - 1).coerceAtLeast(0))
        val window = windows[activePage]
        val visibleCols = (window.last - window.first + 1).coerceAtLeast(1)
        val cellW = maxWidth / visibleCols
        val cellH = if (layout.columns > 6) 56.dp else 64.dp
        val density = androidx.compose.ui.platform.LocalDensity.current
        val cellWpx = with(density) { cellW.toPx() }; val cellHpx = with(density) { cellH.toPx() }
        LaunchedEffect(selected, group.placements, windows) {
            if (windows.size <= 1) return@LaunchedEffect
            val sel = selected?.let { (r, c) -> group.placements.firstOrNull { it.row == r && it.column == c } } ?: return@LaunchedEffect
            val cur = windows[activePage]
            val curVis = minOf(sel.column + sel.columnSpan, cur.last + 1) - maxOf(sel.column, cur.first)
            val needsFull = minOf(sel.columnSpan, minInteractiveCols)
            if (curVis < needsFull || sel.column < cur.first || sel.column + sel.columnSpan > cur.last + 1) {
                val best = windows.indexOfFirst { w -> sel.column >= w.first && sel.column + sel.columnSpan <= w.last + 1 }
                    .takeIf { it >= 0 }
                    ?: windows.indices.maxByOrNull { idx ->
                        val w = windows[idx]
                        minOf(sel.column + sel.columnSpan, w.last + 1) - maxOf(sel.column, w.first)
                    }
                if (best != null && best != activePage) page = best
            }
        }
        var resizeCover by remember(group) { mutableStateOf<Placement?>(null) }
        val freeSlots = remember(group, layout, resizeCover) {
            // An expanding preview covers empty cells before release. Their Add targets must not remain as
            // partly obscured slivers underneath it; cancelling restores them without a configuration write.
            dev.mollikey.core.edit.GroupEditing.freeSlots(group, layout, resizeCover)
        }
        // D71 live preview: while a key is dragged over a cell, the other keys already glide to where the drop would put
        // them; if the drop would be refused, the dragged key's outline turns red. Nothing is saved until the finger lifts.
        var aim by remember(group) { mutableStateOf<Pair<Placement, Pair<Int, Int>>?>(null) }
        val previewed = remember(aim) { aim?.let { (q, to) -> preview?.invoke(q, to.first, to.second) } }
        val refused = aim != null && preview != null && previewed == null
        fun previewOf(p: Placement): Placement? {
            if (previewed == null || group.placements.count { it.buttonId == p.buttonId } != 1) return null
            return previewed.singleOrNull { it.buttonId == p.buttonId }
        }
        Column(Modifier.fillMaxWidth()) {
            if (windows.size > 1) {
                CompositionLocalProvider(LocalLayoutDirection provides faceDirection) {
                    val outlineColor = MaterialTheme.colorScheme.outlineVariant
                    val activeColor = MaterialTheme.colorScheme.primary
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconAction(
                            Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            "Previous columns",
                            enabled = activePage > 0,
                        ) { page = (activePage - 1).coerceAtLeast(0) }
                        Column(
                            Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            val firstColLabel = window.first / unitCols + 1
                            val lastColLabel = ((window.last + 1) + unitCols - 1) / unitCols
                            val totalColLabel = (layout.columns + unitCols - 1) / unitCols
                            Text(
                                "Cols $firstColLabel\u2013$lastColLabel of $totalColLabel",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Canvas(Modifier.fillMaxWidth(0.65f).height(5.dp)) {
                                drawRect(color = outlineColor, size = size)
                                val total = layout.columns.coerceAtLeast(1).toFloat()
                                val startFrac = window.first / total
                                val widthFrac = visibleCols / total
                                drawRect(
                                    color = activeColor,
                                    topLeft = Offset(size.width * startFrac, 0f),
                                    size = Size(size.width * widthFrac, size.height),
                                )
                            }
                        }
                        IconAction(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            "Next columns",
                            enabled = activePage < windows.lastIndex,
                        ) { page = (activePage + 1).coerceAtMost(windows.lastIndex) }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(cellH * layout.rows)) {
                for ((r, c, span) in freeSlots) {
                    val visStart = maxOf(c, window.first)
                    val visEnd = minOf(c + span, window.last + 1)
                    val visSpan = visEnd - visStart
                    if (visSpan <= 0) continue
                    val clickableSlot = onEmpty != null && visSpan >= minInteractiveCols && cellW * visSpan >= 47.5.dp
                    Box(Modifier.offset(cellW * (visStart - window.first), cellH * r).size(cellW * visSpan, cellH).padding(2.dp)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp))
                        .then(if (clickableSlot) Modifier.clickable(role = Role.Button) { onEmpty(r, c) }
                            .semantics { contentDescription = "Empty: add a key at row ${r + 1}, column ${c + 1}" } else Modifier),
                        contentAlignment = Alignment.Center) {
                        if (clickableSlot) Text("+", color = MaterialTheme.colorScheme.primary)
                    }
                }
                group.placements.forEach { p ->
                    val pVisStart = maxOf(p.column, window.first)
                    val pVisEnd = minOf(p.column + p.columnSpan, window.last + 1)
                    val pVisSpan = pVisEnd - pVisStart
                    if (pVisSpan < minOf(p.columnSpan, minInteractiveCols)) return@forEach
                    val b = ws.buttons.firstOrNull { it.id == p.buttonId }
                    val pictured = b?.presentation?.imageAssetId != null || b?.presentation?.iconAssetId != null
                    // What the key shows, as the keyboard shows it: its symbol (D54), else its words, else a picture mark.
                    val symbol = SymbolIcons.vector(b?.presentation?.symbol).takeIf { !pictured }
                        ?: if (b?.presentation?.text.isNullOrEmpty() && pictured) Icons.Filled.Image else null
                    val label = b?.presentation?.text ?: b?.presentation?.contentDescription ?: "?"
                    val displayLabel = if (label == "\u263A") "\u263A\uFE0E" else label
                    val isSel = selection?.contains(p) ?: (selected == (p.row to p.column))
                    // Dragging a key moves it to the cell it is dropped on; the corner handle of the selected key resizes it.
                    var drag by remember(p) { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
                    var grow by remember(p) { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
                    val dragged = aim?.first === p
                    val shown = (if (dragged) null else previewOf(p)) ?: p
                    val sVisStart = maxOf(shown.column, window.first)
                    val x by androidx.compose.animation.core.animateDpAsState(cellW * (sVisStart - window.first), label = "x")
                    val y by androidx.compose.animation.core.animateDpAsState(cellH * shown.row, label = "y")
                    val mark = b?.let { when (tapAction(ws, it)) {
                        is dev.mollikey.core.edit.KeyAction.SendPicture, is dev.mollikey.core.edit.KeyAction.SendRecording -> "↗"
                        is dev.mollikey.core.edit.KeyAction.PlayAloud -> "♪"; is dev.mollikey.core.edit.KeyAction.SayAloud -> "🗣"
                        is dev.mollikey.core.edit.KeyAction.GoTo -> "→"; else -> null } }
                    val hasResizeHandle = isSel && onResizeHalfColumns != null
                    Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(x.roundToPx(), y.roundToPx()) }
                        .size((cellW * pVisSpan + with(density) { (grow.x * horizontal).toDp() }).coerceAtLeast(cellW * minOf(pVisSpan, minimumWidth(layout, p))),
                            (cellH * p.rowSpan + with(density) { grow.y.toDp() }).coerceAtLeast(cellH))
                        .graphicsLayer { translationX = drag.x; translationY = drag.y; if (drag != androidx.compose.ui.geometry.Offset.Zero) { shadowElevation = 8f } }
                        .zIndex(if (drag != androidx.compose.ui.geometry.Offset.Zero || isSel) 1f else 0f)
                        .padding(2.dp)
                        .background(androidx.compose.animation.animateColorAsState(
                            when { isSel -> MaterialTheme.colorScheme.primaryContainer; (p.row to p.column) in flash -> MaterialTheme.colorScheme.tertiaryContainer
                                else -> MaterialTheme.colorScheme.surfaceVariant }, label = "key").value, RoundedCornerShape(6.dp))
                        .border(if (isSel) 3.dp else 1.dp, when { dragged && refused -> MaterialTheme.colorScheme.error; isSel -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.outline }, RoundedCornerShape(6.dp))
                        .then(if (onMove != null) Modifier.pointerInput(p, cellWpx, cellHpx, horizontal) {
                            detectDragGestures(onDragStart = { onKey(p) }, onDragCancel = { drag = androidx.compose.ui.geometry.Offset.Zero; aim = null }, onDragEnd = {
                                val dr = kotlin.math.round(drag.y / cellHpx).toInt(); val dc = kotlin.math.round(drag.x / cellWpx).toInt() * horizontal
                                drag = androidx.compose.ui.geometry.Offset.Zero; aim = null
                                if (dr != 0 || dc != 0) onMove(p, p.row + dr, p.column + dc)
                            }) { change, amount -> change.consume(); drag += amount
                                val to = p.row + kotlin.math.round(drag.y / cellHpx).toInt() to p.column + kotlin.math.round(drag.x / cellWpx).toInt() * horizontal
                                val next = if (to == p.row to p.column) null else p to to
                                if (next?.second != aim?.second) aim = next }
                        } else Modifier)
                        .then(if (selection != null) Modifier.toggleable(isSel, enabled = enabled, role = Role.Checkbox) { onKey(p) }
                            else Modifier.combinedClickable(enabled = enabled, role = Role.Button, onClick = { onKey(p) },
                                onLongClickLabel = if (onMore == null) null else "Key options", onLongClick = onMore?.let { more -> { more(p) } }))
                        .semantics {
                            contentDescription = "${b?.presentation?.spokenLabel ?: b?.let(::keyTitle) ?: p.buttonId}, row ${p.row + 1}, column ${p.column + 1}" + if (isSel && selection == null) ", selected" else ""
                            // D71 for screen readers (WCAG 2.2 SC 2.5.7): the same moves as dragging, saying which key it passes.
                            customActions = (if (onMove != null) moveActions(ws, group, layout, p) { r, c -> onMove(p, r, c) } else emptyList()) +
                                (if (onResizeHalfColumns != null) buildList {
                                    add(CustomAccessibilityAction("Wider") { onResizeHalfColumns(p, p.rowSpan, p.columnSpan * 2 + widthStepHalfColumns(layout, group)); true })
                                    if (p.columnSpan * 2 - widthStepHalfColumns(layout, group) >= minimumWidth(layout, p) * 2) add(CustomAccessibilityAction("Narrower") { onResizeHalfColumns(p, p.rowSpan, p.columnSpan * 2 - widthStepHalfColumns(layout, group)); true })
                                    add(CustomAccessibilityAction("Taller") { onResizeHalfColumns(p, p.rowSpan + 1, p.columnSpan * 2); true })
                                    if (p.rowSpan > 1) add(CustomAccessibilityAction("Shorter") { onResizeHalfColumns(p, p.rowSpan - 1, p.columnSpan * 2); true })
                                } else emptyList())
                        },
                        contentAlignment = Alignment.Center) {
                        // Mirroring the grid must not change a key's authored face. Fit dense-map labels using the
                        // same 55% lower bound as live keys; the full-width picker retains the complete label.
                        CompositionLocalProvider(LocalLayoutDirection provides faceDirection) {
                            if (symbol != null) Icon(symbol, contentDescription = null)
                            else {
                                val faceStyle = LocalTextStyle.current
                                BasicText(displayLabel, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = faceStyle.copy(color = LocalContentColor.current, textAlign = TextAlign.Center,
                                        fontWeight = FontWeight.SemiBold, lineHeight = TextUnit.Unspecified),
                                    autoSize = TextAutoSize.StepBased(minFontSize = faceStyle.fontSize * 0.55f,
                                        maxFontSize = faceStyle.fontSize, stepSize = 0.5.sp),
                                    modifier = Modifier.padding(
                                        start = 4.dp,
                                        end = if (mark != null) 14.dp else 4.dp,
                                        top = if (mark != null) 12.dp else 2.dp,
                                        bottom = if (hasResizeHandle) 14.dp else 2.dp,
                                    ))
                            }
                        }
                        // What the key does, at a glance (keys that send, play, speak or go somewhere look different from typing keys).
                        if (mark != null) Text(mark, style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.TopEnd).padding(3.dp))
                        if (hasResizeHandle) Box(Modifier.align(Alignment.BottomEnd).size(22.dp)
                            .pointerInput(p, cellWpx, cellHpx, horizontal) {
                                detectDragGestures(onDragCancel = { grow = androidx.compose.ui.geometry.Offset.Zero; resizeCover = null }, onDragEnd = {
                                    val rs = (p.rowSpan + kotlin.math.round(grow.y / cellHpx).toInt()).coerceAtLeast(1)
                                    val step = widthStepHalfColumns(layout, group)
                                    val cs = (p.columnSpan * 2 + kotlin.math.round(grow.x / cellWpx * 2 / step).toInt() * step * horizontal).coerceAtLeast(minimumWidth(layout, p) * 2)
                                    grow = androidx.compose.ui.geometry.Offset.Zero
                                    resizeCover = null
                                    if (rs != p.rowSpan || cs != p.columnSpan * 2) onResizeHalfColumns(p, rs, cs)
                                }) { change, amount -> change.consume(); grow += amount
                                    resizeCover = p.copy(
                                        rowSpan = (p.rowSpan + kotlin.math.ceil(grow.y / cellHpx).toInt()).coerceAtLeast(1),
                                        columnSpan = kotlin.math.ceil((p.columnSpan * 2 + kotlin.math.ceil(grow.x * horizontal / cellWpx * 2 / widthStepHalfColumns(layout, group)).toInt() * widthStepHalfColumns(layout, group)).coerceAtLeast(minimumWidth(layout, p) * 2) / 2f).toInt())
                                }
                            }
                            // This is a visual drag cue, not another tiny accessibility target inside the key.
                            // Resizing is offered on the key itself and through the 48 dp tap controls.
                            .clearAndSetSemantics { }) {
                            Icon(Icons.Filled.OpenInFull, contentDescription = null, tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.align(Alignment.BottomEnd).size(12.dp)
                                    .graphicsLayer { scaleX = horizontal.toFloat() })
                        }
                    }
                }
            }
        }
    }
    }
}

/**
 * One group (D43, D45): its grid is the page. Tap "+" to add a key (new or one you have), tap a key to edit, move,
 * resize or remove it. Rename and "add to a keyboard" are in the ⋮ menu; spacing, timing, look, feedback and grid
 * sharing under "More settings".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GroupScreen(a: Authoring, ws: Workspace, groupId: String, go: (Route) -> Unit, replace: (Route) -> Unit, back: () -> Unit,
                         keyboardId: String? = null, contextGroupId: String? = null, initialCell: Pair<Int, Int>? = null) {
    val group = ws.groups.firstOrNull { it.id == groupId }
    if (group == null) {
        val v = ws.groupVariants.firstOrNull { it.id == groupId }
        if (v != null) {
            GroupVariantScreen(a, ws, v, go, replace, back, keyboardId, contextGroupId)
        } else {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ScreenHeader(groupId, null, onBack = null)
                Text("This group no longer exists.")
            }
        }
        return
    }
    val layout = ws.layouts.firstOrNull { it.id == group.layoutId } ?: return
    val layoutUsers = ws.groups.count { it.layoutId == group.layoutId }
    var cell by remember(groupId) { mutableStateOf(initialCell) }
    var selectedButton by remember(groupId) { mutableStateOf(group.placements.firstOrNull { it.row to it.column == initialCell }?.buttonId) }
    val selections = remember(groupId) { linkedMapOf<List<Placement>, Pair<Int, Int>?>() }
    fun rememberCell(placements: List<Placement>, at: Pair<Int, Int>?) {
        selections[placements] = at
        while (selections.size > 50) selections.remove(selections.keys.first())
    }
    LaunchedEffect(group.placements) {
        if (selections.containsKey(group.placements)) cell = selections[group.placements]
        else if (group.placements.none { it.row to it.column == cell && it.buttonId == selectedButton }) cell = null
        selectedButton = group.placements.firstOrNull { it.row to it.column == cell }?.buttonId
    }
    var swapping by remember(groupId) { mutableStateOf(false) }
    var adding by remember(groupId) { mutableStateOf<Pair<Int, Int>?>(null) }
    var renaming by remember(groupId) { mutableStateOf(false) }
    var resizing by remember(groupId) { mutableStateOf(false) }
    var aligning by remember(groupId) { mutableStateOf(false) }
    var addingToBoard by remember(groupId) { mutableStateOf(false) }
    var creatingVariant by remember(groupId) { mutableStateOf(false) }
    var naming by remember(groupId) { mutableStateOf(false) }
    var deleting by remember(groupId) { mutableStateOf(false) }
    var picking by remember(groupId) { mutableStateOf(false) }
    var colourSelection by remember(groupId) { mutableStateOf<Set<Placement>?>(null) }
    var pickingColour by remember(groupId) { mutableStateOf(false) }
    var selectionChanged by remember(groupId) { mutableStateOf(false) }
    val selection = colourSelection
    val selecting = selection != null
    BackHandler(enabled = selecting && !picking && !pickingColour) { colourSelection = null }
    LaunchedEffect(group.placements) {
        colourSelection?.let { selected ->
            if (!group.placements.toSet().containsAll(selected)) {
                colourSelection = emptySet()
                pickingColour = false
                selectionChanged = true
            }
        }
    }
    var keyOptions by remember(groupId) { mutableStateOf(false) }
    var flash by remember(groupId) { mutableStateOf(emptySet<Pair<Int, Int>>()) }
    LaunchedEffect(flash) { if (flash.isNotEmpty()) { kotlinx.coroutines.delay(700); flash = emptySet() } }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    fun arranged(r: EditResult.Applied, moved: Placement) {
        val after = r.state.workspace?.groups?.firstOrNull { it.id == groupId } ?: return
        val changed = after.placements.filter { q -> group.placements.none { it == q } }
        flash = changed.map { it.row to it.column }.toSet()
        val at = r.createdPlacement
        val selected = if (at != null) after.placements.firstOrNull { it.row == at.row && it.column == at.column }
            else changed.firstOrNull { it.buttonId == moved.buttonId }
        selected?.let { cell = it.row to it.column; selectedButton = it.buttonId; rememberCell(after.placements, cell) }
        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
    }
    fun choose(p: Placement) {
        val selected = colourSelection
        if (selected != null) {
            selectionChanged = false
            colourSelection = if (p in selected) selected - p else selected + p
            return
        }
        val from = cell
        if (swapping && from != null) {
            swapping = false
            val moved = group.placements.firstOrNull { it.row to it.column == from } ?: return
            if (from != p.row to p.column) a.perform("Swapped.", then = { arranged(it, moved) }) {
                a.config.swapPlacements(groupId, from.first, from.second, p.row, p.column)
            }
        } else { cell = p.row to p.column; selectedButton = p.buttonId; rememberCell(group.placements, cell) }
    }
    if (picking) AlertDialog(onDismissRequest = { picking = false }, title = {
        Text(if (selecting) "Select keys" else if (swapping) "Swap with" else "Choose a key")
    },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                items(group.placements, key = { "${it.row}:${it.column}" }) { p ->
                    ListItem(headlineContent = { Text(keyTitle(ws, p.buttonId), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text("Row ${p.row + 1} · column ${p.column + 1}") },
                        trailingContent = if (selection != null) ({ Checkbox(p in selection, onCheckedChange = null) }) else null,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).then(if (selection != null)
                            Modifier.toggleable(p in selection, role = Role.Checkbox) { choose(p) }
                        else Modifier.clickable { choose(p); picking = false }))
                }
            }
        }, confirmButton = { TextButton(onClick = { picking = false }) { Text("Close") } })
    // Only a pack's group is read-only (D57: built-ins are edited in place). Built-ins aren't deleted (Restore needs them).
    val readOnly = groupId in a.readOnly.groups
    val deletable = groupId !in a.builtIn.groups
    /** Your own copy; your keyboards that used the original now use the copy (built-in keyboards keep theirs). */
    fun copy() = a.create("Made your copy of “${group.name ?: groupId}”. It is yours to change.", { w ->
        Copying.copyGroup(w, groupId).let { (w2, id) ->
            w2.copy(keyboards = w2.keyboards.map { k -> if (k.id !in a.builtIn.keyboards && groupId in k.groupIds) k.copy(groupIds = k.groupIds.map { if (it == groupId) id else it }) else k }) to id
        }
    }) { id -> replace(Route.Group(id)) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (selection != null) {
            ScreenHeader("Select keys", null, onBack = null) {
                IconAction(Icons.AutoMirrored.Filled.ViewList, "Select keys from a list", enabled = !a.busy) { picking = true }
                IconAction(Icons.Filled.Close, "Cancel key selection", enabled = !a.busy) { colourSelection = null }
            }
            Text("${selection.size} selected", style = MaterialTheme.typography.bodyMedium)
            if (selectionChanged) Text("The selected keys changed. Select them again.", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = { colourSelection = group.placements.toSet(); selectionChanged = false },
                    enabled = !a.busy && !readOnly,
                ) { Text("Select all") }
                OutlinedButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        val targetRows = if (selection.isEmpty()) {
                            group.placements.minOfOrNull { it.row }?.let(::setOf) ?: emptySet()
                        } else {
                            selection.mapTo(LinkedHashSet()) { it.row }
                        }
                        colourSelection = group.placements.filterTo(LinkedHashSet()) { it.row in targetRows }
                        selectionChanged = false
                    },
                    enabled = group.placements.isNotEmpty() && !a.busy && !readOnly,
                ) { Text("Row select") }
                OutlinedButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = { pickingColour = true },
                    enabled = selection.isNotEmpty() && !a.busy && !readOnly,
                ) { Text("Change key colour") }
                OutlinedButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        a.perform("Reset colour for selected keys.", then = { colourSelection = null }) {
                            a.config.setPlacementBackground(groupId, selection, null)
                        }
                    },
                    enabled = selection.any { it.background != null } && !a.busy && !readOnly,
                ) { Text("Reset key colour") }
                OutlinedButton(
                    modifier = Modifier.heightIn(min = 48.dp),
                    onClick = {
                        a.perform("Removed selected keys.", then = { colourSelection = null }) {
                            a.config.removePlacements(groupId, selection)
                        }
                    },
                    enabled = selection.isNotEmpty() && selection.size < group.placements.size && !a.busy && !readOnly,
                ) { Text("Remove selected") }
            }
            GroupGrid(ws, group, layout, selected = null, onEmpty = null, onKey = ::choose, enabled = !a.busy, selection = selection)
            if (pickingColour) {
                val colours = selection.map { it.background }.distinct()
                AlertDialog(onDismissRequest = { pickingColour = false }, title = { Text("Colour for selected keys") }, text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text("This applies wherever this group is used.")
                        ColorRow("Key colour", colours.singleOrNull(), null, setHere = "set for these positions",
                            unset = if (colours.size > 1) "mixed" else "inherited", canReset = colours.any { it != null }) { colour ->
                            pickingColour = false
                            a.perform("Colour saved for selected keys.", then = { colourSelection = null }) {
                                a.config.setPlacementBackground(groupId, selection, colour)
                            }
                        }
                    }
                }, confirmButton = { TextButton(onClick = { pickingColour = false }) { Text("Cancel") } })
            }
            return@Column
        }
        ScreenHeader(groupTitle(ws, groupId), if (readOnly) null else "Tap + to add a key. Tap a key to change it, or drag it to move it.", onBack = null) {
            IconAction(Icons.AutoMirrored.Filled.ViewList, "Choose a key", enabled = !a.busy) { picking = true }
            var menu by remember { mutableStateOf(false) }
            Box {
                IconAction(Icons.Filled.MoreVert, "Group options") { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (!readOnly) DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { menu = false; renaming = true })
                    if (!readOnly) DropdownMenuItem(text = { Text("Align rows") }, leadingIcon = { Icon(Icons.Filled.AspectRatio, null) }, onClick = { menu = false; aligning = true })
                    if (!readOnly) DropdownMenuItem(text = { Text("Select keys") }, enabled = !a.busy,
                        onClick = { menu = false; swapping = false; selectionChanged = false; colourSelection = emptySet() })
                    DropdownMenuItem(text = { Text("Copy") }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) }, onClick = { menu = false; copy() })
                    DropdownMenuItem(text = { Text("Create language version") }, leadingIcon = { Icon(Icons.Filled.Language, null) }, onClick = { menu = false; creatingVariant = true })
                    DropdownMenuItem(text = { Text("Add to keyboard") }, leadingIcon = { Icon(Icons.Filled.Keyboard, null) }, onClick = { menu = false; addingToBoard = true })
                    if (deletable) DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = { menu = false; deleting = true })
                }
            }
        }
        if (readOnly) ReadOnlyBanner("group", packOf(ws, dev.mollikey.core.model.Kind.GROUP, groupId)) { copy() }
        else RestoreOriginal(a, dev.mollikey.core.model.Kind.GROUP, groupId, "group")
        if (!readOnly && swapping) Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.SwapHoriz, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("Tap the other key", color = MaterialTheme.colorScheme.primary)
        }
        // A group no key reaches, said here too, with the same one-tap fix as on the keyboard page.
        val strandedIn = remember(ws, groupId) { ws.keyboards.filter { k -> k.id !in a.readOnly.keyboards && groupId in dev.mollikey.core.edit.Wayfinding.unreachableGroups(ws, k.id) } }
        strandedIn.firstOrNull()?.let { k ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Unreachable", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { contentDescription = "No key in ${k.name ?: k.id} opens this group yet" })
                Info("No key in “${k.name ?: k.id}” opens this group yet. Fix adds a key there that opens it, and a key here to go back.", "Unreachable")
                IconTextAction(Icons.Filled.AddLink, "Fix", "Add keys to go there and back") {
                    a.perform("Added a key to open ${group.name ?: groupId} and a key to come back.") { a.config.edit { w -> dev.mollikey.core.edit.Wayfinding.addWayThereAndBack(w, k.id, groupId) } }
                }
            }
        }
        GroupGrid(ws, group, layout, cell, enabled = !a.busy, onEmpty = if (readOnly || a.busy) null else { r, c -> swapping = false; cell = null; selectedButton = null; rememberCell(group.placements, null); adding = r to c },
            onMore = if (readOnly) null else { p -> swapping = false; choose(p); keyOptions = true },
            onKey = ::choose,
            // D71: dropped in its own row it slides in and the keys between make room; dropped onto a key in another row,
            // the two swap (far away = swap); anywhere else it moves, the keys in the way sliding aside.
            onMove = if (readOnly || a.busy) null else { p, r, c ->
                if (swapsWith(group, p, r, c)) a.perform("Swapped.", then = { res -> arranged(res, p) }) { a.config.swapPlacements(groupId, p.row, p.column, r, c) }
                else a.perform("Moved.", then = { res -> arranged(res, p) }) { a.config.movePlacement(groupId, p.row, p.column, r, c) }
            },
            // The same rule, worked out on a copy while the finger is still down (null: the drop would be refused).
            preview = if (readOnly) null else { p, r, c ->
                runCatching {
                    val after = if (swapsWith(group, p, r, c)) dev.mollikey.core.edit.GroupEditing.swapPlacements(ws, groupId, p.row, p.column, r, c)
                        else dev.mollikey.core.edit.GroupEditing.movePlacement(ws, groupId, p.row, p.column, r, c)
                    after.groups.first { it.id == groupId }.placements
                }.getOrNull()
            },
            onResizeHalfColumns = if (readOnly || a.busy) null else { p, rs, cs -> a.perform("Resized.", then = { res -> arranged(res, p) }) { a.config.resizePlacementHalfColumns(groupId, p.row, p.column, rs, cs) } },
            flash = flash)
        if (!readOnly) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${layout.rows} \u00D7 ${layout.columns}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).semantics { contentDescription = "Grid of ${layout.rows} rows and ${layout.columns} columns" })
            IconAction(Icons.Filled.AspectRatio, "Change size") { resizing = true }
        }

        val p = cell?.let { (r, c) -> group.placements.firstOrNull { it.row == r && it.column == c } }
        if (p != null) {
            if (readOnly) OutlinedButton(
                onClick = { go(Route.Key(p.buttonId, Spot(groupId, p.row, p.column, keyboardId, contextGroupId))) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null); Text(keyTitle(ws, p.buttonId))
            }
            else SelectedKeyPanel(a, ws, groupId, layout, p, onOpen = { go(Route.Key(p.buttonId, Spot(groupId, p.row, p.column, keyboardId, contextGroupId))) },
                onArranged = { res -> arranged(res, p) }, onSwap = { swapping = true }, onRemoved = { cell = null },
                openOptions = keyOptions, onOptionsOpened = { keyOptions = false })
        }

        adding?.let { (r, c) ->
            KeyPicker(a, ws, "Add a key here", extra = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { adding = null; go(Route.NewKey(Spot(groupId, r, c))) }, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("New key")
                    }
                    // D73: a recorded voice in a few taps (record, words, done).
                    Button(onClick = { adding = null; go(Route.NewKey(Spot(groupId, r, c), voice = true)) }, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)) {
                        Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Voice")
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
            }, onDismiss = { adding = null }) { id ->
                adding = null
                a.perform("Added “${keyTitle(ws, id)}”.", then = { res -> arranged(res, Placement(id, r, c)) }) {
                    a.config.addPlacement(groupId, id, r, c)
                }
            }
        }
        if (resizing) {
            var rows by remember { mutableIntStateOf(layout.rows) }
            var cols by remember { mutableIntStateOf(layout.columns) }
            AlertDialog(onDismissRequest = { resizing = false }, title = { Text("Grid size") },
                text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (layoutUsers > 1) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Shared \u00D7$layoutUsers", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Info("This grid is shared: the change applies to all $layoutUsers groups that use it. To change only this group, use More settings \u203A Make this grid its own.", "Shared grid")
                    }
                    GridSizeChooser(rows, cols) { r, c -> rows = r; cols = c }
                } },
                confirmButton = { TextButton(onClick = { resizing = false; a.perform("The grid is now $rows × $cols.") { a.config.resizeLayout(layout.id, rows, cols) } }) { Text("Save") } },
                dismissButton = { TextButton(onClick = { resizing = false }) { Text("Cancel") } })
        }
        if (aligning) RowAlignmentDialog(a, ws, group, layout, cell?.first, onDismiss = { aligning = false }) { rows, policy ->
            aligning = false
            a.perform(if (policy == null) "Rows are free to place." else "Rows aligned.", then = { res ->
                res.state.workspace?.groups?.firstOrNull { it.id == groupId }?.let { after ->
                    cell = null; selectedButton = null; rememberCell(after.placements, null)
                    flash = after.placements.filter { it !in group.placements }.map { it.row to it.column }.toSet()
                }
            }) { a.config.setRowAlignment(groupId, rows, policy) }
        }
        if (renaming) NameDialog("Rename group", group.name ?: "", onDismiss = { renaming = false }) { n -> renaming = false; a.perform("Renamed.") { a.config.renameGroup(groupId, n) } }
        if (creatingVariant) NameDialog("New language version", onDismiss = { creatingVariant = false }) { n ->
            creatingVariant = false
            a.perform("Created “$n”.", then = { r -> r.createdId?.let { go(Route.Group(it, keyboardId)) } }) {
                a.config.createGroupVariant(n, groupId)
            }
        }
        if (addingToBoard) AlertDialog(onDismissRequest = { addingToBoard = false }, confirmButton = {}, title = { Text("Add “${group.name ?: groupId}” to…") },
            dismissButton = { TextButton(onClick = { addingToBoard = false }) { Text("Cancel") } },
            text = { Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                Button(onClick = { addingToBoard = false; naming = true }, modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("New keyboard")
                }
                ws.keyboards.filter { groupId !in it.groupIds }.sortedBy { it.id in a.builtIn.keyboards }.forEach { k ->
                    val name = k.name ?: k.id
                    val installed = k.id in a.readOnly.keyboards
                    val source = if (installed) packOf(ws, dev.mollikey.core.model.Kind.KEYBOARD, k.id) else null
                    val detail = if (installed) "Copy to edit · " + (source?.let { "From $it" } ?: "Installed pack") else null
                    NavRow(name, detail) {
                        addingToBoard = false
                        if (installed) {
                            go(Route.Keyboard(k.id))
                        } else {
                            a.perform("Added to $name.") {
                                val result = a.config.addGroupToKeyboard(k.id, groupId)
                                if (result is EditResult.Unavailable && "Declare" in result.message) {
                                    a.config.addGroupToKeyboard(k.id, groupId, true)
                                } else result
                            }
                        }
                    }
                }
            } })
        if (naming) NameDialog("New keyboard", onDismiss = { naming = false }) { n ->
            naming = false
            a.create("Created the keyboard “$n”.", { w -> CreationFlows.newKeyboard(w, n, CreationFlows.GroupChoice.Existing(groupId), declareNeededStates = true) }) { id -> go(Route.Keyboard(id)) }
        }

        if (deleting) ConfirmDelete("Delete “${group.name ?: groupId}”?", "Its keys stay in the Library.",
            onDismiss = { deleting = false }) {
            deleting = false
            a.perform("Deleted “${group.name ?: groupId}”.", then = { back() }) { a.config.edit { w -> Deleting.deleteGroup(w, groupId) } }
        }

        if (!readOnly) MoreSettings("More settings") { GroupMoreSettings(a, ws, group, layout, layoutUsers, keyboardId) }
        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupVariantScreen(
    a: Authoring,
    ws: Workspace,
    v: GroupVariant,
    go: (Route) -> Unit,
    replace: (Route) -> Unit,
    back: () -> Unit,
    keyboardId: String?,
    contextGroupId: String?,
) {
    val base = ws.groups.firstOrNull { it.id == v.baseGroupId }
    val readOnly = v.id in a.readOnly.groups
    val deletable = v.id !in a.builtIn.groups
    var renaming by remember(v.id) { mutableStateOf(false) }
    var deleting by remember(v.id) { mutableStateOf(false) }
    var addingToBoard by remember(v.id) { mutableStateOf(false) }
    var namingBoard by remember(v.id) { mutableStateOf(false) }
    var pickingBaseKey by remember(v.id) { mutableStateOf(false) }
    var choosingActionForKey by remember(v.id) { mutableStateOf<String?>(null) }
    var replacingKey by remember(v.id) { mutableStateOf<String?>(null) }
    var pickingTriggerForKey by remember(v.id) { mutableStateOf<String?>(null) }
    var editingBinding by remember(v.id) { mutableStateOf<Triple<String, Trigger, VariantOverride?>?>(null) }

    fun copyVariant() = a.create("Made your copy of “${groupTitle(ws, v.id)}”.", { w ->
        val taken = (w.groups.map { it.id } + w.groupVariants.map { it.id }).toSet()
        val baseId = "my-" + v.id.removePrefix("my-").take(54)
        val newId = (sequenceOf(baseId) + generateSequence(2) { it + 1 }.map { "$baseId-$it" }).first { it !in taken }
        val copied = v.copy(id = newId, name = "My ${groupTitle(ws, v.id)}")
        w.copy(groupVariants = w.groupVariants + copied) to newId
    }) { id -> replace(Route.Group(id, keyboardId)) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ScreenHeader(
            groupTitle(ws, v.id),
            "Language version of “${groupTitle(ws, v.baseGroupId)}”. Changes apply only to this version.",
            onBack = null,
        ) {
            var menu by remember { mutableStateOf(false) }
            Box {
                IconAction(Icons.Filled.MoreVert, "Group options") { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (!readOnly) DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { menu = false; renaming = true })
                    DropdownMenuItem(text = { Text("Add to keyboard") }, leadingIcon = { Icon(Icons.Filled.Keyboard, null) }, onClick = { menu = false; addingToBoard = true })
                    if (!readOnly && deletable) DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = { menu = false; deleting = true })
                }
            }
        }
        if (readOnly) ReadOnlyBanner("group variant", packOf(ws, Kind.GROUP, v.id)) { copyVariant() }
        else RestoreOriginal(a, Kind.GROUP, v.id, "group")

        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Based on ${groupTitle(ws, v.baseGroupId)}", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(
                    onClick = { go(Route.Group(v.baseGroupId, keyboardId, contextGroupId ?: v.id)) },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                ) { Text("Open ${groupTitle(ws, v.baseGroupId)}") }
            }
        }

        SectionTitle("Key overrides")
        val byButton = v.overrides.groupBy { it.buttonId }
        if (byButton.isEmpty()) {
            Text(
                "No key overrides yet. This version uses every key from ${groupTitle(ws, v.baseGroupId)}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            byButton.forEach { (buttonId, overrides) ->
                val baseTitle = keyTitle(ws, buttonId)
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(baseTitle, fontWeight = FontWeight.SemiBold)
                        val replacementId = overrides.lastOrNull { it.replaceWithButtonId != null }?.replaceWithButtonId
                        if (replacementId != null) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Replaced by ${keyTitle(ws, replacementId)}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                if (!readOnly) {
                                    IconAction(Icons.Filled.Edit, "Change replacement for $baseTitle", enabled = !a.busy) { replacingKey = buttonId }
                                    IconAction(Icons.Filled.SettingsBackupRestore, "Reset replacement for $baseTitle", enabled = !a.busy) {
                                        a.perform("Reset replacement in ${groupTitle(ws, v.id)}.") {
                                            a.config.setVariantButtonReplacement(v.id, buttonId, null)
                                        }
                                    }
                                }
                            }
                        }
                        overrides.filter { it.trigger != null && it.effectId != null }.forEach { ov ->
                            val trig = ov.trigger!!
                            val eff = ws.effects.firstOrNull { it.id == ov.effectId }
                            val trigName = Describe.trigger(trig)
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "$trigName: ${Describe.effect(eff, { groupTitle(ws, it) }, { id -> ws.keyboards.firstOrNull { k -> k.id == id }?.name ?: id })}",
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    if (trig.stepDirection != null && ov.stepDistanceDp != null) {
                                        val d = ov.stepDistanceDp!!
                                        Text("${if (d == d.toInt().toFloat()) d.toInt().toString() else d.toString()} dp per step", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                if (!readOnly) {
                                    IconAction(Icons.Filled.Edit, "Edit $trigName override for $baseTitle", enabled = !a.busy) {
                                        editingBinding = Triple(buttonId, trig, ov)
                                    }
                                    IconAction(Icons.Filled.RemoveCircleOutline, "Remove $trigName override for $baseTitle", enabled = !a.busy) {
                                        a.perform("Removed $trigName override in ${groupTitle(ws, v.id)}.") {
                                            a.config.setVariantBindingOverride(v.id, buttonId, trig, null)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (!readOnly && base != null) {
            OutlinedButton(
                onClick = { pickingBaseKey = true },
                enabled = !a.busy,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Add key override")
            }
        }
        Spacer(Modifier.height(16.dp))
    }

    if (pickingBaseKey && base != null) {
        val baseButtons = remember(base) { base.placements.map { it.buttonId }.distinct() }
        AlertDialog(
            onDismissRequest = { pickingBaseKey = false },
            title = { Text("Choose a key from ${groupTitle(ws, base.id)}") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(baseButtons, key = { it }) { bid ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                                pickingBaseKey = false
                                choosingActionForKey = bid
                            }.padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(keyTitle(ws, bid), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { pickingBaseKey = false }) { Text("Cancel") } },
        )
    }

    choosingActionForKey?.let { bid ->
        AlertDialog(
            onDismissRequest = { choosingActionForKey = null },
            title = { Text("Override “${keyTitle(ws, bid)}”") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { choosingActionForKey = null; replacingKey = bid },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                    ) { Text("Replace with another key") }
                    OutlinedButton(
                        onClick = { choosingActionForKey = null; pickingTriggerForKey = bid },
                        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                    ) { Text("Override a gesture") }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { choosingActionForKey = null }) { Text("Cancel") } },
        )
    }

    replacingKey?.let { bid ->
        KeyPicker(a, ws, "Replace “${keyTitle(ws, bid)}” with", onDismiss = { replacingKey = null }) { replacementId ->
            replacingKey = null
            a.perform("Replaced key in ${groupTitle(ws, v.id)}.") {
                a.config.setVariantButtonReplacement(v.id, bid, replacementId)
            }
        }
    }

    pickingTriggerForKey?.let { bid ->
        AlertDialog(
            onDismissRequest = { pickingTriggerForKey = null },
            title = { Text("Choose a gesture for “${keyTitle(ws, bid)}”") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(Trigger.entries) { trig ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                                pickingTriggerForKey = null
                                editingBinding = Triple(bid, trig, v.overrides.firstOrNull { it.buttonId == bid && it.trigger == trig })
                            }.padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(Describe.trigger(trig), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { pickingTriggerForKey = null }) { Text("Cancel") } },
        )
    }

    editingBinding?.let { (bid, trig, existing) ->
        val direction = trig.stepDirection
        val existingEffect = existing?.effectId?.let { eid -> ws.effects.firstOrNull { it.id == eid } }
            ?: direction?.let { Effect.MoveCursor("", it) }
        var distance by remember(editingBinding) {
            mutableStateOf(existing?.stepDistanceDp?.let { if (it == it.toInt().toFloat()) it.toInt().toString() else it.toString() }.orEmpty())
        }
        val number = distance.trim().replace(',', '.').toFloatOrNull()
        val valid = direction == null || distance.isBlank() || (number != null && number in Binding.STEP_DISTANCE_RANGE)
        EffectDialog(
            Describe.trigger(trig),
            existingEffect,
            ws,
            editorShortcuts = direction == null,
            onDismiss = { editingBinding = null },
            canSave = valid,
            extra = if (direction == null) null else {
                {
                    OutlinedTextField(
                        distance,
                        { distance = it },
                        Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Step distance (dp)") },
                        placeholder = { Text(Binding.DEFAULT_STEP_DISTANCE_DP.toInt().toString()) },
                        isError = !valid,
                        supportingText = if (valid) null else { { Text("Use 1–400 dp.") } },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                }
            },
        ) { effect ->
            editingBinding = null
            a.perform("Saved override in ${groupTitle(ws, v.id)}.") {
                a.config.setVariantBindingOverride(v.id, bid, trig, effect, number.takeIf { direction != null })
            }
        }
    }

    if (renaming) NameDialog("Rename language version", v.name ?: "", onDismiss = { renaming = false }) { n ->
        renaming = false
        a.perform("Renamed.") { a.config.renameGroupVariant(v.id, n) }
    }

    if (deleting) ConfirmDelete(
        "Delete “${groupTitle(ws, v.id)}”?",
        "The base group “${groupTitle(ws, v.baseGroupId)}” is kept.",
        onDismiss = { deleting = false },
    ) {
        deleting = false
        a.perform("Deleted “${groupTitle(ws, v.id)}”.", then = { back() }) { a.config.deleteGroupVariant(v.id) }
    }

    if (addingToBoard) AlertDialog(
        onDismissRequest = { addingToBoard = false },
        confirmButton = {},
        title = { Text("Add “${groupTitle(ws, v.id)}” to…") },
        dismissButton = { TextButton(onClick = { addingToBoard = false }) { Text("Cancel") } },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                Button(onClick = { addingToBoard = false; namingBoard = true }, modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("New keyboard")
                }
                ws.keyboards.filter { v.id !in it.groupIds }.sortedBy { it.id in a.builtIn.keyboards }.forEach { k ->
                    val name = k.name ?: k.id
                    val installed = k.id in a.readOnly.keyboards
                    val source = if (installed) packOf(ws, Kind.KEYBOARD, k.id) else null
                    val detail = if (installed) "Copy to edit · " + (source?.let { "From $it" } ?: "Installed pack") else null
                    NavRow(name, detail) {
                        addingToBoard = false
                        if (installed) go(Route.Keyboard(k.id))
                        else a.perform("Added to $name.") {
                            val result = a.config.addGroupToKeyboard(k.id, v.id)
                            if (result is EditResult.Unavailable && "Declare" in result.message) {
                                a.config.addGroupToKeyboard(k.id, v.id, true)
                            } else result
                        }
                    }
                }
            }
        },
    )

    if (namingBoard) NameDialog("New keyboard", onDismiss = { namingBoard = false }) { n ->
        namingBoard = false
        a.create("Created the keyboard “$n”.", { w ->
            CreationFlows.newKeyboard(w, n, CreationFlows.GroupChoice.Existing(v.id), declareNeededStates = true)
        }) { id -> go(Route.Keyboard(id)) }
    }
}

/** An explicit post-edit policy; free rows and every existing layout keep their authored positions. */
@Composable
private fun RowAlignmentDialog(a: Authoring, ws: Workspace, group: Group, layout: Layout, initialRow: Int?, onDismiss: () -> Unit,
                               onSave: (Set<Int>, dev.mollikey.core.model.RowAlignment?) -> Unit) {
    val boards by produceState<List<String>?>(null, ws, group.id) {
        value = withContext(Dispatchers.Default) { a.config.keyboardsUsing(dev.mollikey.core.model.ObjectRef(dev.mollikey.core.model.Kind.GROUP, group.id))
            .mapNotNull { id -> ws.keyboards.firstOrNull { it.id == id }?.let { readable(it.name, it.id) } }.sorted() }
    }
    var row by remember { mutableStateOf(initialRow) }
    var choosingRow by remember { mutableStateOf(false) }
    fun currentPolicy(r: Int?) = if (r == null) group.rowAlignments.values.distinct().singleOrNull()
        ?.takeIf { group.rowAlignments.size == layout.rows } else group.rowAlignments[r]
    var policy by remember(row) { mutableStateOf(currentPolicy(row)) }
    var chosen by remember(row) { mutableStateOf(row != null || (0 until layout.rows).map { group.rowAlignments[it] }.distinct().size == 1) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Align rows") }, text = {
        Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(boards?.joinToString()?.ifEmpty { "Not in a keyboard" } ?: "Checking uses…", style = MaterialTheme.typography.bodySmall)
            if (boards != null) {
            Box {
                OutlinedButton(onClick = { choosingRow = true }, modifier = Modifier.defaultMinSize(minHeight = 48.dp)) { Text(row?.let { "Row ${it + 1}" } ?: "All rows") }
                DropdownMenu(expanded = choosingRow, onDismissRequest = { choosingRow = false }) {
                    DropdownMenuItem(text = { Text("All rows") }, onClick = { row = null; choosingRow = false })
                    for (r in 0 until layout.rows) DropdownMenuItem(text = { Text("Row ${r + 1}") }, onClick = { row = r; choosingRow = false })
                }
            }
            val choices = listOf(null to "Free", dev.mollikey.core.model.RowAlignment.LEFT to "Left",
                dev.mollikey.core.model.RowAlignment.CENTRE to "Centre", dev.mollikey.core.model.RowAlignment.RIGHT to "Right")
            if (!chosen) Text("Mixed", style = MaterialTheme.typography.bodySmall)
            choices.forEach { (value, label) ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = chosen && policy == value, role = Role.RadioButton, onClick = { policy = value; chosen = true }), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = chosen && policy == value, onClick = null)
                    Spacer(Modifier.width(8.dp)); Text(label)
                }
            }
            Info("Directions mean the phone's physical left and right. Alignment packs keys in their existing order after an edit is saved. Tall keys stay fixed. Free stops alignment and keeps the current positions. This group changes wherever it is used; an exact centre can refine its shared grid without moving other groups.", "Row alignment")
            }
        }
    }, confirmButton = { TextButton(enabled = chosen && boards != null && !a.busy, onClick = { onSave(row?.let { setOf(it) } ?: (0 until layout.rows).toSet(), policy) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** The selected key: open it, or change where it sits. Moving and sizing open on demand, so the panel stays small. */
@Composable
private fun KeyWidthUnitDialog(a: Authoring, ws: Workspace, groupId: String, layout: Layout, p: Placement, onDismiss: () -> Unit) {
    val boards by produceState<List<String>?>(null, ws, layout.id) {
        value = withContext(Dispatchers.Default) {
            a.config.keyboardsUsing(dev.mollikey.core.model.ObjectRef(dev.mollikey.core.model.Kind.LAYOUT, layout.id))
                .mapNotNull { id -> ws.keyboards.firstOrNull { it.id == id }?.let { readable(it.name, it.id) } }.sorted()
        }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("New key width") }, text = {
        Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(boards?.joinToString()?.ifEmpty { "Not in a keyboard" } ?: "Checking uses…", style = MaterialTheme.typography.bodySmall)
            if (boards != null) {
                Text("New keys and minimum sizing will use this key’s width. Existing positions stay as they are.")
                TextButton(onClick = { onDismiss(); a.perform("Using the grid’s default width.") { a.config.resetGridKeyWidthUnit(layout.id) } }, enabled = !a.busy,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)) {
                    Text("Use grid default")
                }
            }
        }
    }, confirmButton = { TextButton(enabled = boards != null && !a.busy, onClick = {
        onDismiss(); a.perform("New key width set.") { a.config.useKeyWidthAsUnit(groupId, p.row, p.column) }
    }) { Text("Use this width") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SelectedKeyPanel(a: Authoring, ws: Workspace, groupId: String, layout: Layout, p: Placement, onOpen: () -> Unit, onArranged: (EditResult.Applied) -> Unit,
                             onSwap: () -> Unit, onRemoved: () -> Unit, openOptions: Boolean = false, onOptionsOpened: () -> Unit = {}) {
    val group = ws.groups.first { it.id == groupId }
    var replacing by remember(p) { mutableStateOf(false) }
    var menu by remember(p) { mutableStateOf(false) }
    var arranging by remember(groupId) { mutableStateOf(false) }
    var choosingUnit by remember(p) { mutableStateOf(false) }
    LaunchedEffect(openOptions) { if (openOptions) { menu = true; onOptionsOpened() } }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(keyTitle(ws, p.buttonId), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                IconAction(Icons.Filled.Edit, "Edit key", enabled = !a.busy, onClick = onOpen)
                if (arranging) IconAction(Icons.Filled.Close, "Close movement controls") { arranging = false }
                Box {
                    IconAction(Icons.Filled.MoreVert, "Key options", enabled = !a.busy) { menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Move or resize") }, leadingIcon = { Icon(Icons.Filled.AspectRatio, null) }, onClick = { menu = false; arranging = true })
                        DropdownMenuItem(text = { Text("Swap") }, leadingIcon = { Icon(Icons.Filled.SwapHoriz, null) }, onClick = { menu = false; onSwap() })
                        DropdownMenuItem(text = { Text("Taller") }, leadingIcon = { Icon(Icons.Filled.UnfoldMore, null) }, onClick = { menu = false
                            a.perform("Resized.", then = onArranged) { a.config.resizePlacement(groupId, p.row, p.column, p.rowSpan + 1, p.columnSpan) } })
                        if (p.rowSpan > 1) DropdownMenuItem(text = { Text("Shorter") }, leadingIcon = { Icon(Icons.Filled.UnfoldLess, null) }, onClick = { menu = false
                            a.perform("Resized.", then = onArranged) { a.config.resizePlacement(groupId, p.row, p.column, p.rowSpan - 1, p.columnSpan) } })
                        DropdownMenuItem(text = { Text("New key width") }, onClick = { menu = false; choosingUnit = true })
                        DropdownMenuItem(text = { Text("Replace") }, leadingIcon = { Icon(Icons.Filled.FindReplace, null) }, onClick = { menu = false; replacing = true })
                        DropdownMenuItem(text = { Text("Remove") }, leadingIcon = { Icon(Icons.Filled.RemoveCircleOutline, null) }, onClick = {
                            menu = false; a.perform("Removed from this group (the key is kept in Library › Keys).") { a.config.removePlacement(groupId, p.row, p.column) }; onRemoved()
                        })
                    }
                }
            }
            if (arranging) {
                // Gestures stay primary; the same operations remain available through ordinary taps.
                fun move(dr: Int, dc: Int) = a.perform("Moved.", then = onArranged) { a.config.movePlacement(groupId, p.row, p.column, p.row + dr, p.column + dc * columnStepToRight(layout)) }
                fun span(dr: Int, dc: Int) = a.perform("Resized.", then = onArranged) { a.config.resizePlacementHalfColumns(groupId, p.row, p.column, p.rowSpan + dr, p.columnSpan * 2 + dc * widthStepHalfColumns(layout, group)) }
                // These arrows say physical left/right, independently of the app language or the grid direction.
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconAction(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Move left", enabled = !a.busy) { move(0, -1) }
                    IconAction(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Move right", enabled = !a.busy) { move(0, 1) }
                    IconAction(Icons.Filled.KeyboardArrowUp, "Move up", enabled = !a.busy) { move(-1, 0) }
                    IconAction(Icons.Filled.KeyboardArrowDown, "Move down", enabled = !a.busy) { move(1, 0) }
                    VerticalDivider(Modifier.height(32.dp).padding(horizontal = 2.dp))
                    // Size: the direction and + or -; said in words to screen readers.
                    @Composable
                    fun SizeButton(face: String, said: String, enabled: Boolean = true, go: () -> Unit) {
                        OutlinedButton(
                            onClick = go,
                            enabled = enabled && !a.busy,
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                            modifier = Modifier.weight(1f).defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .semantics { contentDescription = said },
                        ) { Text(face, maxLines = 1, softWrap = false) }
                    }
                    SizeButton("\u2194+", "Wider") { span(0, 1) }
                    SizeButton("\u2194\u2212", "Narrower", p.columnSpan * 2 - widthStepHalfColumns(layout, group) >= minimumWidth(layout, p) * 2) { span(0, -1) }
                }
                }
                // D68 whole editing-unit labels; normal half-width steps change the displayed integer by one.
                keyWidthWords(group, p, widthStepHalfColumns(layout, group), unitsPerColumn = 2)?.let { w ->
                    Text(w, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (choosingUnit) KeyWidthUnitDialog(a, ws, groupId, layout, p) { choosingUnit = false }
    if (replacing) KeyPicker(a, ws, "Put a different key here", onDismiss = { replacing = false }) { id ->
        replacing = false; a.perform("Replaced with “${keyTitle(ws, id)}”.") { a.config.replacePlacementButton(groupId, p.row, p.column, id) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupMoreSettings(a: Authoring, ws: Workspace, group: Group, layout: Layout, layoutUsers: Int, keyboardId: String? = null) {
    val groupId = group.id
    val boards by produceState<List<String>?>(null, ws, groupId) {
        value = withContext(Dispatchers.Default) {
            a.config.keyboardsUsing(dev.mollikey.core.model.ObjectRef(dev.mollikey.core.model.Kind.GROUP, groupId))
                .mapNotNull { id -> ws.keyboards.firstOrNull { it.id == id }?.let { readable(it.name, it.id) } }.sorted()
        }
    }
    val boardsOf = ws.keyboards.filter { groupId in it.groupIds }
    var selectedBoardId by remember(groupId, keyboardId, boardsOf) {
        mutableStateOf(keyboardId?.takeIf { id -> boardsOf.any { it.id == id } } ?: boardsOf.firstOrNull()?.id)
    }
    val board = boardsOf.firstOrNull { it.id == selectedBoardId } ?: boardsOf.firstOrNull()
    SectionTitle("Used in")
    Text(boards?.joinToString()?.ifEmpty { "Nowhere yet" } ?: "Checking uses…", style = MaterialTheme.typography.bodySmall)
    if (boardsOf.size > 1) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            boardsOf.forEach { b ->
                FilterChip(
                    selected = board?.id == b.id,
                    onClick = { selectedBoardId = b.id },
                    label = { Text(readable(b.name, b.id)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
    SectionTitle("Grid", "A grid can be shared by several groups: a change to a shared grid changes all of them.")
    Text(if (layoutUsers > 1) "Shared \u00D7$layoutUsers" else "Own", style = MaterialTheme.typography.bodySmall)
    var choosingLayout by remember(groupId) { mutableStateOf(false) }
    var spacing by remember(groupId) { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (layoutUsers > 1) CompactIconTextButton(Icons.Filled.ContentCopy, "Make own", "Make this grid its own") { a.perform("This group now has its own grid.") { a.config.copyLayoutForGroup(groupId) } }
        Box {
            CompactIconTextButton(Icons.Filled.FindReplace, "Other grid", "Use another group's grid") { choosingLayout = true }
            DropdownMenu(expanded = choosingLayout, onDismissRequest = { choosingLayout = false }) {
                ws.layouts.filter { it.id != group.layoutId }.forEach { l ->
                    DropdownMenuItem(text = { Text("${l.id} \u00B7 ${l.rows}\u00D7${l.columns} \u00B7 \u00D7${ws.groups.count { it.layoutId == l.id }}") },
                        onClick = { choosingLayout = false; a.perform("Now uses “${l.id}”.") { a.config.setGroupLayout(groupId, l.id) } })
                }
            }
        }
        CompactIconTextButton(Icons.Filled.AspectRatio, "Spacing", "Spacing and direction") { spacing = true }
    }
    if (spacing) LayoutSpacingDialog(layout, layoutUsers, onDismiss = { spacing = false }) { h, v, p, d ->
        spacing = false
        a.perform("Spacing saved${if (layoutUsers > 1) " for all $layoutUsers groups" else ""}.") {
            a.config.setLayoutSpacing(layout.id, h, v, p).let { if (it is EditResult.Applied && d != layout.horizontalDirection) a.config.setLayoutDirection(layout.id, d) else it }
        }
    }

    // Timing, look and feedback: the keyboard's, unless set for this group (D47).
    val fromBoard = board?.let { "the keyboard “${readable(it.name, it.id)}”" } ?: "its keyboard"
    fun clear(change: (Group) -> Group, done: String) = a.perform(done) { a.config.edit { w -> w.copy(groups = w.groups.map { if (it.id == groupId) change(it) else it }) } }

    var groupTiming by remember(groupId) { mutableStateOf(false) }
    val longPress = group.interaction?.longPressMs ?: board?.interaction?.longPressMs ?: ws.app.interaction?.longPressMs ?: dev.mollikey.core.resolve.TimingResolver.DEFAULT.longPressMs
    Cascaded("Timing", "Long press after $longPress ms", if (board?.interaction != null) fromBoard else if (ws.app.interaction != null) "the app" else "the defaults", "this group", "the keyboard",
        setHere = group.interaction != null, onUseParent = { clear({ it.copy(interaction = null) }, "Timing follows the keyboard again.") }) {
        CompactIconTextButton(Icons.Filled.Edit, "Timing", "Timing for this group's keys") { groupTiming = true }
    }
    if (groupTiming) TimingDialog("Timing for this group's keys", group.interaction, "the keyboard", onDismiss = { groupTiming = false }) { t ->
        groupTiming = false; a.perform("Timing saved.") { a.config.setInteractionTiming(TimingTarget.OfGroup(groupId), t) }
    }

    // D62: row height from the keyboard or the app, unless this group sets its own; picture groups start taller.
    val pictures = group.placements.any { p -> ws.buttons.firstOrNull { it.id == p.buttonId }?.presentation?.imageAssetId != null }
    val heightFrom = if (board != null) dev.mollikey.core.resolve.KeyHeightResolver.resolve(ws.app, board, group.copy(keyHeightDp = null), pictures) else null
    val inheritedHeight = heightFrom?.value ?: (if (pictures) dev.mollikey.core.resolve.KeyHeightResolver.PICTURES_DP else ws.app.keyHeightDp ?: dev.mollikey.core.resolve.KeyHeightResolver.DEFAULT_DP)
    Cascaded("Key height", "${(group.keyHeightDp ?: inheritedHeight).toInt()} dp", sourceWords(ws, heightFrom?.provenance?.get("keyHeightDp") ?: if (pictures) null else "the app"),
        "this group", "the keyboard", setHere = group.keyHeightDp != null,
        onUseParent = { a.perform("Key height follows the keyboard again.") { a.config.setGroupKeyHeight(groupId, null) } }) {
        HeightSetting(group.keyHeightDp, inheritedHeight, "For this group", onSet = { h -> a.perform("Key height ${h.toInt()} dp for this group.") { a.config.setGroupKeyHeight(groupId, h) } }, onDefault = null)
    }

    val groupProfileUsage by produceState<StyleUsage?>(null, ws, group.styleProfileId) {
        value = group.styleProfileId?.let { pid -> withContext(Dispatchers.Default) { a.config.styleUsage(pid) } }
    }
    var editingProfile by remember(groupId) { mutableStateOf<String?>(null) }
    var fullStyleOverride by remember(groupId) { mutableStateOf(false) }
    val explain = remember(ws, groupId, board?.id) {
        if (board != null && group.placements.isNotEmpty()) a.config.explain(board.id, groupId, group.placements.first().buttonId) else emptyMap()
    }
    val go = group.styleOverride ?: StyleProperties()
    val ownStyle = go != StyleProperties()
    val lookSet = group.styleProfileId != null || ownStyle
    val lookValue = if (lookSet) listOfNotNull(group.styleProfileId?.let { "Style “${profileName(ws, it)}”" }, if (ownStyle) "its own style overrides" else null).joinToString(" with ")
        else board?.themeId?.let { t -> "Theme “${ws.themes.firstOrNull { it.id == t }?.let { readable(it.name, it.id) } ?: t}”" } ?: "The keyboard's look"
    Cascaded("Look", lookValue, fromBoard, "this group", "the keyboard", setHere = lookSet,
        onUseParent = { clear({ it.copy(styleProfileId = null, styleOverride = null) }, "The look follows the keyboard again.") }) {
        StyleReference("Shared style", ws, group.styleProfileId, groupProfileUsage, noneLabel = "None: keys use the keyboard's and theme's.",
            onChoose = { pid -> a.perform("Style chosen.") { a.config.setGroupStyleProfile(groupId, pid) } },
            onEditShared = { editingProfile = it },
            onDetach = { a.perform("This group now has its own copy of the style.") { a.config.detachStyle(StyleUser.OfGroup(groupId)) } },
            onCreateAndUse = { n -> a.perform("Created and chose $n.") {
                when (val c = a.config.createStyleProfile(n)) { is EditResult.Applied -> a.config.setGroupStyleProfile(groupId, c.createdId); else -> c }
            } }, isReadOnly = { id -> a.readOnly.has(dev.mollikey.core.model.Kind.STYLE_PROFILE, id) })
        ColorRow("Key colour", go.background, explain["style.background"], setHere = "set for this group", unset = "not set for this group") { c ->
            a.perform("Key colour saved.") { a.config.setGroupStyleOverride(groupId, go.copy(background = c)) } }
        ColorRow("Text colour", go.foreground, explain["style.foreground"], setHere = "set for this group", unset = "not set for this group") { c ->
            a.perform("Text colour saved.") { a.config.setGroupStyleOverride(groupId, go.copy(foreground = c)) } }
        CompactIconTextButton(Icons.Filled.Tune, "Full style override…", "Text size, weight, corner radius, border, padding") { fullStyleOverride = true }
        if (fullStyleOverride) {
            StyleOverrideDialog("Group style overrides", group.styleOverride, explain = explain,
                unset = "inherited from keyboard", setHere = "set for this group",
                onDismiss = { fullStyleOverride = false },
                onReset = { a.perform("Group style overrides cleared.") { a.config.setGroupStyleOverride(groupId, null) } },
                onSave = { props ->
                    fullStyleOverride = false
                    a.perform("Group style overrides saved.") { a.config.setGroupStyleOverride(groupId, props.takeIf { it != StyleProperties() }) }
                })
        }
    }
    editingProfile?.let { pid ->
        val u by produceState<StyleUsage?>(null, ws, pid) { value = withContext(Dispatchers.Default) { a.config.styleUsage(pid) } }
        StyleProfileDialog(ws, pid, u, onDismiss = { editingProfile = null },
            onRename = { n -> a.perform("Style renamed.") { a.config.renameStyleProfile(pid, n) } },
            onSave = { look, props -> a.perform("Shared style saved.") { a.config.setStyleProfileLook(pid, look, props) } })
    }

    val fbUsages by produceState<Map<String, FeedbackUsage>>(emptyMap(), ws) { value = withContext(Dispatchers.Default) { a.config.feedbackUsages() } }
    var editingShared by remember(groupId) { mutableStateOf<String?>(null) }
    var editingOverride by remember(groupId) { mutableStateOf(false) }
    val feedbackSet = group.feedbackProfileId != null || group.feedbackOverride != null
    val profileShown = group.feedbackProfileId ?: board?.feedbackProfileId
    val feedbackValue = (profileShown?.let { "“" + readable(ws.feedbackProfiles.firstOrNull { p -> p.id == it }?.name, it) + "”" } ?: "Default feedback") +
        if (group.feedbackOverride != null) " with changes" else ""
    Cascaded("Feedback", feedbackValue, if (board?.feedbackProfileId != null) fromBoard else if (ws.app.feedback != null) "the app" else "the defaults", "this group", "the keyboard",
        setHere = feedbackSet, onUseParent = { clear({ it.copy(feedbackProfileId = null, feedbackOverride = null) }, "Feedback follows the keyboard again.") }) {
        FeedbackReference("Feedback profile", ws, group.feedbackProfileId, group.feedbackProfileId?.let { fbUsages[it] },
            noneLabel = "None: keys follow the keyboard.",
            onChoose = { pid -> a.perform("Feedback chosen.") { a.config.setFeedbackProfileFor(FeedbackUser.OfGroup(groupId), pid) } },
            onEditShared = { editingShared = it },
            onDetach = { a.perform("This group now has its own copy.") { a.config.detachFeedback(FeedbackUser.OfGroup(groupId)) } },
            onCreateAndUse = { n -> a.perform("Created and chose $n.") {
                when (val c = a.config.createFeedbackProfile(n)) { is EditResult.Applied -> a.config.setFeedbackProfileFor(FeedbackUser.OfGroup(groupId), c.createdId); else -> c } } }, isReadOnly = { id -> a.readOnly.has(dev.mollikey.core.model.Kind.FEEDBACK_PROFILE, id) })
        FeedbackOwnSettings(group.feedbackOverride, emptyList(),
            onReset = { rest -> a.perform("Back to inherited.") { a.config.setGroupFeedbackOverride(groupId, rest) } },
            onEdit = { editingOverride = true }, editLabel = if (group.feedbackOverride == null) "Set for this group only…" else "Change this group's own settings…")
    }
    editingShared?.let { pid ->
        ws.feedbackProfiles.firstOrNull { it.id == pid }?.let { pr ->
            FeedbackSettingsDialog("Shared feedback “${pr.name ?: pr.id}”", ws, pr, describeFeedbackUsage(fbUsages[pid]) + ". Saving changes it everywhere it is used.",
                "Save", onDismiss = { editingShared = null },
                onSave = { f -> editingShared = null; a.perform("Shared feedback saved.") { a.config.setFeedbackProfileSettings(pid, f) } },
                onRename = { n -> a.perform("Renamed.") { a.config.renameFeedbackProfile(pid, n) } })
        }
    }
    if (editingOverride) FeedbackSettingsDialog("Feedback for this group only", ws, group.feedbackOverride ?: FeedbackProfile(),
        "Only what you set here differs; everything else follows the keyboard.", "Save", onDismiss = { editingOverride = false },
        onSave = { f -> editingOverride = false; a.perform("Saved.") { a.config.setGroupFeedbackOverride(groupId, f) } })
}

/**
 * "Width: 3 · usual key: 2": the key's width in whole grid units, beside the group's usual key width (its most common
 * span). Owner (15 October): whole units rather than "1.5 keys" — each Wider/Narrower tap changes the number by one,
 * and there is no decimal to read (1.5 / 1,5) or to hear from a screen reader; the usual width gives the scale.
 */
internal fun keyWidthWords(g: Group, p: Placement, editingStep: Int = 1, unitsPerColumn: Int = 1): String? {
    val usual = g.placements.groupingBy { it.columnSpan }.eachCount().maxByOrNull { it.value }?.key ?: return null
    val denominator = unitsPerColumn.coerceAtLeast(1)
    val step = editingStep.takeIf { it > 0 && usual * denominator % it == 0 && p.columnSpan * denominator % it == 0 } ?: denominator
    val width = p.columnSpan * denominator / step
    return if (p.columnSpan == usual) "Width: $width (the usual)" else "Width: $width · usual key: ${usual * denominator / step}"
}

/** "Move left, before ‘a’", "Move up": the moves a key can make, named by the neighbour it passes (D71). */
private fun moveActions(ws: Workspace, g: Group, l: Layout, p: Placement, move: (Int, Int) -> Unit): List<androidx.compose.ui.semantics.CustomAccessibilityAction> {
    fun name(q: Placement) = ws.buttons.firstOrNull { it.id == q.buttonId }?.let { it.presentation.spokenLabel ?: keyTitle(it) } ?: q.buttonId
    fun horizontalAction(direction: String, step: Int): CustomAccessibilityAction? {
        val destination = p.column + step
        if (destination !in 0..(l.columns - p.columnSpan)) return null
        val neighbour = g.placements.firstOrNull { it.row == p.row &&
            if (step < 0) it.column + it.columnSpan == p.column else it.column == p.column + p.columnSpan }
        val order = if (step < 0) "before" else "after"
        val label = neighbour?.let { "Move $direction, $order ‘${name(it)}’" } ?: "Move $direction"
        return CustomAccessibilityAction(label) { move(p.row, destination); true }
    }
    val right = columnStepToRight(l)
    return listOfNotNull(
        horizontalAction("left", -right),
        horizontalAction("right", right),
        if (p.row > 0) androidx.compose.ui.semantics.CustomAccessibilityAction("Move up") { move(p.row - 1, p.column); true } else null,
        if (p.row + p.rowSpan < l.rows) androidx.compose.ui.semantics.CustomAccessibilityAction("Move down") { move(p.row + 1, p.column); true } else null,
    )
}

/** D71: dropped onto a key in another row, the two swap (far away = swap); anywhere else the key moves and others slide. */
private fun swapsWith(g: Group, p: Placement, r: Int, c: Int): Boolean =
    g.placements.firstOrNull { it !== p && r in it.row until it.row + it.rowSpan && c in it.column until it.column + it.columnSpan }?.let { it.row != p.row } == true
