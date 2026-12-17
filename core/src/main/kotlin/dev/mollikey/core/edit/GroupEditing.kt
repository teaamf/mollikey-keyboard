package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/**
 * Group, layout and placement editing (visual editor slice 3).
 * - Placements have no identity; commands address one through the containing group and a cell it covers.
 * - A placement command changes an occurrence in its group only: it never modifies the shared Button.
 * - Layouts are reusable. Choosing another layout, copying one for a single group, and changing a shared layout are
 *   distinct operations; the last affects every group that uses it.
 * - Grid layouts forbid overlap and out-of-bounds placements (VAL-005/006). Commands refuse such results with a
 *   readable reason, atomically. D71: a move or a wider key makes room by sliding the keys in its row (never other
 *   rows); swapping a far-away key is its own explicit command.
 */
object GroupEditing {
    data class Arrangement(val workspace: Workspace, val placement: Placement)
    /** A new group on an existing layout. A group needs at least one key, so [firstButtonId] is placed at the top left. */
    fun createGroup(ws: Workspace, name: String, layoutId: String, firstButtonId: String): Pair<Workspace, String> {
        if (name.isBlank()) throw Refusal("A group needs a name")
        val layout = layout(ws, layoutId)
        button(ws, firstButtonId)
        if (layout.rows < 1 || layout.columns < 1) throw Refusal("Layout '$layoutId' has no cells")
        val taken = (ws.groups.map { it.id } + ws.groupVariants.map { it.id }).toSet()
        val id = uniqueId(slug(name, "group"), taken)
        return ws.copy(groups = ws.groups + Group(id, name.trim(), layoutId, listOf(Placement(firstButtonId, 0, 0, columnSpan = KeyWidthEditing.unit(layout))))) to id
    }

    fun renameGroup(ws: Workspace, groupId: String, name: String): Workspace {
        if (name.isBlank()) throw Refusal("A group needs a name")
        return update(ws, groupId) { it.copy(name = name.trim()) }
    }

    fun setPlacementBackground(ws: Workspace, groupId: String, expected: Set<Placement>, background: String?): Workspace {
        val group = group(ws, groupId)
        if (ObjectRef(Kind.GROUP, groupId) in Packs.owned(ws)) throw Refusal("Make an editable copy of this pack's group first")
        if (expected.isEmpty()) throw Refusal("Select keys to change their colour")
        if (!group.placements.toSet().containsAll(expected)) throw Refusal("The selected keys changed. Select them again")
        val updated = group.copy(placements = group.placements.map { placement ->
            if (placement in expected) placement.copy(background = background) else placement
        })
        return ws.copy(groups = ws.groups.map { if (it.id == groupId) updated else it })
    }

    /** Use another existing layout; refused if any key would fall outside it. */
    fun setGroupLayout(ws: Workspace, groupId: String, layoutId: String): Workspace {
        val l = layout(ws, layoutId)
        return update(ws, groupId) { g ->
            val outside = g.placements.filterNot { fits(it, l) }
            if (outside.isNotEmpty()) throw Refusal("${count(outside.size, "key")} would be outside the ${l.rows}×${l.columns} layout '${l.id}'")
            g.copy(layoutId = layoutId)
        }
    }

    // --- Layouts ---------------------------------------------------------------------------------------------------

    /** A new grid layout; its id says its size ("grid-4x10"). */
    fun createLayout(ws: Workspace, rows: Int, columns: Int): Pair<Workspace, String> {
        checkSize(rows, columns)
        val id = uniqueId("grid-${rows}x$columns", ws.layouts.map { it.id }.toSet())
        return ws.copy(layouts = ws.layouts + Layout(id, rows, columns)) to id
    }

    /** Give [groupId] its own copy of its layout, so later layout changes affect this group only. */
    fun copyLayoutForGroup(ws: Workspace, groupId: String): Pair<Workspace, String> {
        val g = group(ws, groupId)
        val l = layout(ws, g.layoutId)
        val id = uniqueId("${l.id}-${g.id}".take(58), ws.layouts.map { it.id }.toSet())
        return update(ws.copy(layouts = ws.layouts + l.copy(id = id)), groupId) { it.copy(layoutId = id) } to id
    }

    /**
     * Change a (possibly shared) layout's size. Every group using it changes coordinate system, so this is refused if
     * any key of any of those groups would fall outside, naming them.
     */
    fun resizeLayout(ws: Workspace, layoutId: String, rows: Int, columns: Int): Workspace {
        val previous = layout(ws, layoutId)
        if (rows !in 1..30 || columns < 1 || columns.toLong() > 30L * previous.columnScale)
            throw Refusal("Rows must be 1–30 and columns must fit this grid's subdivision")
        val l = previous.copy(rows = rows, columns = columns)
        val blocked = ws.groups.filter { it.layoutId == layoutId }.mapNotNull { g ->
            g.placements.count { !fits(it, l) }.takeIf { it > 0 }?.let { "${count(it, "key")} in ${g.name ?: g.id}" }
        }
        if (blocked.isNotEmpty()) throw Refusal("A ${rows}×$columns layout would leave keys outside: ${blocked.joinToString("; ")}")
        return ws.copy(layouts = ws.layouts.map { if (it.id == layoutId) l else it }, groups = ws.groups.map { g ->
            if (g.layoutId == layoutId) g.copy(rowAlignments = g.rowAlignments.filterKeys { it < rows }) else g
        })
    }

    /** Groups that use [layoutId]: "Used by N groups". */
    fun groupsUsingLayout(ws: Workspace, layoutId: String): List<String> = ws.groups.filter { it.layoutId == layoutId }.map { it.id }

    // --- Placements --------------------------------------------------------------------------------------------------

    fun addPlacement(ws: Workspace, groupId: String, buttonId: String, row: Int, column: Int, rowSpan: Int = 1, columnSpan: Int? = null): Workspace {
        button(ws, buttonId)
        return update(ws, groupId) { g ->
            val p = Placement(buttonId, row, column, rowSpan, columnSpan ?: KeyWidthEditing.unit(layout(ws, g.layoutId)))
            g.copy(placements = g.placements + checked(ws, g, p, ignoring = null))
        }
    }

    /** Remove the key covering a cell from this group. The Button itself stays (it may be used elsewhere). */
    fun removePlacement(ws: Workspace, groupId: String, row: Int, column: Int): Workspace = update(ws, groupId) { g ->
        val i = indexAt(g, row, column)
        if (g.placements.size == 1) throw Refusal("A group needs at least one key")
        g.copy(placements = g.placements.filterIndexed { j, _ -> j != i })
    }

    /** Remove all [expected] key occurrences from this group atomically, keeping at least one key in the group. */
    fun removePlacements(ws: Workspace, groupId: String, expected: Set<Placement>): Workspace {
        val group = group(ws, groupId)
        if (ObjectRef(Kind.GROUP, groupId) in Packs.owned(ws)) throw Refusal("Make an editable copy of this pack's group first")
        if (expected.isEmpty()) throw Refusal("Select keys to remove")
        if (!group.placements.toSet().containsAll(expected)) throw Refusal("The selected keys changed. Select them again")
        val remaining = group.placements.filter { it !in expected }
        if (remaining.isEmpty()) throw Refusal("A group needs at least one key")
        return update(ws, groupId) { it.copy(placements = remaining) }
    }

    /**
     * D71 (owner, 24 October): move the key covering a cell so its top-left corner is at ([toRow], [toColumn]), the way
     * people expect: into free space it just moves; one step next to a key, the two change places (each keeps its
     * width); further along its own row, the keys in between slide over into the space it left; into another row, the
     * keys in the way slide to the nearest free cells (right first, then left), or one key of the same width swaps.
     * Only the keys in that row move, never other rows. Refused only when the row truly has no room, with the reason.
     */
    fun movePlacement(ws: Workspace, groupId: String, row: Int, column: Int, toRow: Int, toColumn: Int): Workspace =
        moveWithLocation(ws, groupId, row, column, toRow, toColumn).workspace

    fun moveWithLocation(ws: Workspace, groupId: String, row: Int, column: Int, toRow: Int, toColumn: Int): Arrangement {
        var selected: Placement? = null
        val result = update(ws, groupId) { g ->
        val i = indexAt(g, row, column)
        val p = g.placements[i]
        selected = p
        val l = layout(ws, g.layoutId)
        val target = p.copy(row = toRow, column = toColumn)
        if (target == p) return@update g
        if (!fits(target, l)) throw Refusal("That is outside the ${l.rows}×${l.columns} layout")
        val others = g.placements.filterIndexed { j, _ -> j != i }
        fun done(list: List<Placement>) = g.copy(placements = list.also { finalCheck(ws, it, l); selected = it.last() })
        // Free space: just move.
        if (others.none { overlaps(target, it) }) return@update done(others + target)
        if (p.rowSpan != 1) throw Refusal("'${label(ws, p.buttonId)}' spans several rows; use Swap to exchange it with another key")
        val sameRow = toRow == p.row
        // One step next to a key in the same row: the two change places, each keeping its width.
        if (sameRow && kotlin.math.abs(toColumn - p.column) == 1) {
            val right = toColumn > p.column
            val n = others.firstOrNull { it.row == p.row && it.rowSpan == 1 && (if (right) it.column == p.column + p.columnSpan else it.column + it.columnSpan == p.column) }
                ?: throw Refusal("The key beside it spans several rows; use Swap")
            val moved = if (right) p.copy(column = n.column + n.columnSpan - p.columnSpan) else p.copy(column = n.column)
            val shifted = if (right) n.copy(column = p.column) else n.copy(column = n.column + p.columnSpan)
            return@update done(others.map { if (it === n) shifted else it } + moved)
        }
        // Further along its own row, or into another row: the keys in the way slide toward free space.
        val order = if (sameRow) listOf(toColumn < p.column) else listOf(true, false)   // true: push right
        for (pushRight in order) slide(others, target, pushRight, l)?.let { return@update done(it + target) }
        // Another row with exactly one key of the same width in the way, at the same place: swap them.
        val blockers = others.filter { overlaps(target, it) }
        if (!sameRow && blockers.size == 1 && blockers[0].columnSpan == p.columnSpan && blockers[0].rowSpan == 1 && blockers[0].column == toColumn)
            return@update done(others.map { if (it === blockers[0]) it.copy(row = p.row, column = p.column) else it } + target)
        throw Refusal("Row ${toRow + 1} has no room for '${label(ws, p.buttonId)}'; make room or use Swap")
        }
        return Arrangement(result, requireNotNull(selected))
    }

    /**
     * Make room for [target] in its row by sliding the single-row keys in the way right (or left) into the nearest free
     * cells, keeping their widths and order; null when the row runs out of room or a key in the way spans several rows.
     */
    private fun slide(others: List<Placement>, target: Placement, pushRight: Boolean, l: Layout): List<Placement>? {
        val inRow = others.filter { it.row <= target.row && target.row < it.row + it.rowSpan }
        val moved = java.util.IdentityHashMap<Placement, Placement>()
        if (pushRight) {
            var cursor = target.column + target.columnSpan
            for (k in inRow.filter { it.column + it.columnSpan > target.column }.sortedBy { it.column }) {
                if (k.column >= cursor) break
                if (k.rowSpan != 1) return null
                val nk = k.copy(column = cursor); cursor = nk.column + nk.columnSpan
                if (cursor > l.columns) return null
                moved[k] = nk
            }
        } else {
            var cursor = target.column
            for (k in inRow.filter { it.column < target.column + target.columnSpan }.sortedByDescending { it.column + it.columnSpan }) {
                if (k.column + k.columnSpan <= cursor) break
                if (k.rowSpan != 1) return null
                val nk = k.copy(column = cursor - k.columnSpan); cursor = nk.column
                if (cursor < 0) return null
                moved[k] = nk
            }
        }
        return others.map { moved[it] ?: it }
    }

    /** Guard for every rearrangement: nothing outside the grid, nothing overlapping. */
    private fun finalCheck(ws: Workspace, list: List<Placement>, l: Layout) {
        list.firstOrNull { !fits(it, l) }?.let { throw Refusal("'${label(ws, it.buttonId)}' would be outside the ${l.rows}×${l.columns} layout") }
        overlap(list)?.let { (x, y) -> throw Refusal("'${label(ws, x.buttonId)}' and '${label(ws, y.buttonId)}' would overlap") }
    }

    /**
     * Change the span of the key covering a cell. Geometry only: the Button's style is untouched. D71: a wider key
     * pushes the keys beside it in its row toward free cells (right first, then left) instead of being refused; a
     * taller key still needs free cells below.
     */
    fun resizePlacement(ws: Workspace, groupId: String, row: Int, column: Int, rowSpan: Int, columnSpan: Int): Workspace =
        resizeWithLocation(ws, groupId, row, column, rowSpan, columnSpan).workspace

    fun resizeWithLocation(ws: Workspace, groupId: String, row: Int, column: Int, rowSpan: Int, columnSpan: Int): Arrangement {
        var selected: Placement? = null
        val result = update(ws, groupId) { g ->
        val i = indexAt(g, row, column)
        val old = g.placements[i]
        selected = old
        val resized = old.copy(rowSpan = rowSpan, columnSpan = columnSpan)
        val l = layout(ws, g.layoutId)
        if (resized.rowSpan < 1 || resized.columnSpan < 1) throw Refusal("A key must be at least one cell wide and high")
        val others = g.placements.filterIndexed { j, _ -> j != i }
        fun done(list: List<Placement>) = g.copy(placements = list.also { finalCheck(ws, it, l); selected = it.last() })
        if (fits(resized, l) && others.none { overlaps(resized, it) }) return@update done(others + resized)
        if (resized.rowSpan != old.rowSpan || resized.rowSpan != 1) { checked(ws, g, resized, ignoring = i); return@update done(others + resized) }
        // Wider: push the keys on the right; at the edge or without room there, keep the right edge and push left.
        if (fits(resized, l)) slide(others, resized, pushRight = true, l)?.let { return@update done(it + resized) }
        val leftGrown = resized.copy(column = old.column + old.columnSpan - resized.columnSpan)
        if (fits(leftGrown, l)) slide(others, leftGrown, pushRight = false, l)?.let { return@update done(it + leftGrown) }
        throw Refusal("Row ${old.row + 1} has no room for '${label(ws, old.buttonId)}' to be wider")
        }
        return Arrangement(result, requireNotNull(selected))
    }

    /**
     * Exchange two keys: each moves into the other's slot and takes its size, so keys of different widths swap
     * without the author resizing anything first (the grid adapts to the person, not the other way round). Two
     * existing slots always fit; the checks below stay as a guard.
     */
    fun swapPlacements(ws: Workspace, groupId: String, row: Int, column: Int, otherRow: Int, otherColumn: Int): Workspace = update(ws, groupId) { g ->
        val a = indexAt(g, row, column); val b = indexAt(g, otherRow, otherColumn)
        if (a == b) throw Refusal("That is the same key")
        val pa = g.placements[a]; val pb = g.placements[b]
        val list = g.placements.toMutableList()
        list[a] = pb.copy(buttonId = pa.buttonId, background = pa.background)
        list[b] = pa.copy(buttonId = pb.buttonId, background = pb.background)
        val l = layout(ws, g.layoutId)
        listOf(list[a], list[b]).forEach { p -> if (!fits(p, l)) throw Refusal("'${label(ws, p.buttonId)}' doesn't fit there") }
        overlap(list)?.let { (x, y) -> throw Refusal("'${label(ws, x.buttonId)}' and '${label(ws, y.buttonId)}' would overlap") }
        g.copy(placements = list)
    }

    /** Put another (existing) Button at the key covering a cell. Neither Button is modified. */
    fun replacePlacementButton(ws: Workspace, groupId: String, row: Int, column: Int, buttonId: String): Workspace {
        button(ws, buttonId)
        return update(ws, groupId) { g ->
            val i = indexAt(g, row, column)
            g.copy(placements = g.placements.toMutableList().also { it[i] = it[i].copy(buttonId = buttonId) })
        }
    }

    data class FreeSlot(val row: Int, val column: Int, val columnSpan: Int)

    /** Adjacent subdivisions make one ordinary Add target; isolated fractions cannot create undersized new keys. */
    fun freeSlots(group: Group, layout: Layout, extraCover: Placement? = null): List<FreeSlot> = buildList {
        // A readable but invalid JSON draft may still be opened in the authoring app. Never loop on a zero step.
        if (layout.columnScale !in setOf(1, 2, 4) || layout.rows !in 1..30 || layout.columns < 1 ||
            layout.columns.toLong() > 30L * layout.columnScale) return@buildList
        val unit = KeyWidthEditing.unit(layout)
        if (unit !in 1..layout.columns) return@buildList
        val placements = group.placements + listOfNotNull(extraCover)
        for (r in 0 until layout.rows) {
            var c = 0
            while (c < layout.columns) {
                if (placements.any { covers(it, r, c) }) { c++; continue }
                val start = c
                while (c < layout.columns && placements.none { covers(it, r, c) }) c++
                var column = start
                while (column + unit <= c) {
                    add(FreeSlot(r, column, unit)); column += unit
                }
            }
        }
    }

    /** The first free ordinary-key slot, scanning rows then columns, or null when none fits. */
    fun firstFreeCell(ws: Workspace, groupId: String): Pair<Int, Int>? {
        val g = group(ws, groupId); val l = layout(ws, g.layoutId)
        return freeSlots(g, l).firstOrNull()?.let { it.row to it.column }
    }

    /** A workspace with a temporary keyboard showing just [groupId] (and the states it needs), for previewing it. */
    fun previewWorkspace(ws: Workspace, groupId: String): Pair<Workspace, String> {
        if (ws.groups.none { it.id == groupId } && ws.groupVariants.none { it.id == groupId }) throw Refusal("There is no group '$groupId'")
        val id = "preview-$groupId".take(64)
        val probe = ws.copy(keyboards = ws.keyboards.filter { it.id != id } + Keyboard(id, groupIds = listOf(groupId)))
        val states = KeyboardPackages.export(probe, id)!!.workspace.states.map { it.id }
        return probe.copy(keyboards = probe.keyboards.map { if (it.id == id) it.copy(stateIds = states) else it }) to id
    }

    // --- Roles inferred from references -----------------------------------------------------------------------------

    /**
     * Groups used only as pop-ups: shown by a ShowPopup and never navigated to or listed by a keyboard. The model keeps
     * one Group type; pickers filter by the role a group plays, inferred here, so a popup isn't offered as a keyboard
     * group just because it is structurally a Group.
     */
    fun popupOnlyGroups(ws: Workspace): Set<String> {
        val effects = ws.effects
        val shown = effects.filterIsInstance<Effect.ShowPopup>().map { it.groupId }.toSet()
        val navigated = effects.filterIsInstance<Effect.Navigate>().map { it.groupId }.toSet() +
            ws.keyboards.flatMap { it.groupIds } + ws.groupVariants.map { it.baseGroupId }
        return shown - navigated
    }

    // --- helpers -----------------------------------------------------------------------------------------------------

    private fun group(ws: Workspace, id: String): Group = ws.groups.firstOrNull { it.id == id }
        ?: ws.groupVariants.firstOrNull { it.id == id }?.let { throw Refusal("'${it.name ?: it.id}' is a variant of '${it.baseGroupId}'; edit its keys there") }
        ?: throw Refusal("There is no group '$id'")

    private fun layout(ws: Workspace, id: String) = ws.layouts.firstOrNull { it.id == id } ?: throw Refusal("There is no layout '$id'")
    private fun button(ws: Workspace, id: String) = ws.buttons.firstOrNull { it.id == id } ?: throw Refusal("There is no key '$id'")
    private fun label(ws: Workspace, buttonId: String) = ws.buttons.firstOrNull { it.id == buttonId }?.presentation?.let { it.text ?: it.contentDescription } ?: buttonId

    /**
     * Apply [change] to one group. When its geometry changed, its placements are put back in reading order (row, then
     * column): accessibility services announce keys in placement order, so a moved key must not be read out of place.
     * Columns are logical, counted from the layout's start edge (the renderer draws column 0 at the right in an RTL
     * layout), so ascending columns is reading order in both directions; device test `screenReaderOrderFollows…`.
     */
    private fun update(ws: Workspace, groupId: String, change: (Group) -> Group): Workspace {
        val before = group(ws, groupId)
        return ws.copy(groups = ws.groups.map { g ->
            if (g.id != groupId) g else change(g).let { c -> if (c.placements == before.placements) c else c.copy(placements = c.placements.sortedWith(compareBy({ it.row }, { it.column }))) }
        })
    }

    private fun indexAt(g: Group, row: Int, column: Int): Int =
        g.placements.indexOfFirst { covers(it, row, column) }.takeIf { it >= 0 } ?: throw Refusal("There is no key at row ${row + 1}, column ${column + 1}")

    private fun covers(p: Placement, row: Int, column: Int) = row in p.row until p.row + p.rowSpan && column in p.column until p.column + p.columnSpan

    private fun fits(p: Placement, l: Layout) = p.row >= 0 && p.column >= 0 && p.rowSpan >= 1 && p.columnSpan >= 1 &&
        p.row.toLong() + p.rowSpan <= l.rows && p.column.toLong() + p.columnSpan <= l.columns

    /** [p] if it fits the group's grid and overlaps no other key (except the one at [ignoring], which it replaces). */
    private fun checked(ws: Workspace, g: Group, p: Placement, ignoring: Int?): Placement {
        if (p.rowSpan < 1 || p.columnSpan < 1) throw Refusal("A key must be at least one cell wide and high")
        val l = layout(ws, g.layoutId)
        if (!fits(p, l)) throw Refusal("That is outside the ${l.rows}×${l.columns} layout")
        g.placements.forEachIndexed { j, other ->
            if (j != ignoring && overlaps(p, other)) throw Refusal("That position is occupied by '${label(ws, other.buttonId)}'")
        }
        return p
    }

    private fun overlaps(a: Placement, b: Placement) =
        a.row < b.row + b.rowSpan && b.row < a.row + a.rowSpan && a.column < b.column + b.columnSpan && b.column < a.column + a.columnSpan

    private fun overlap(list: List<Placement>): Pair<Placement, Placement>? {
        for (i in list.indices) for (j in i + 1 until list.size) if (overlaps(list[i], list[j])) return list[i] to list[j]
        return null
    }

    private fun checkSize(rows: Int, columns: Int) { if (rows !in 1..30 || columns !in 1..30) throw Refusal("Rows and columns must be between 1 and 30") }

    private fun count(n: Int, noun: String) = "$n $noun${if (n == 1) "" else "s"}"

    private fun slug(name: String, fallback: String) = name.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }.joinToString("")
        .trim('-').replace(Regex("-+"), "-").ifEmpty { fallback }.take(58)

    private fun uniqueId(base: String, taken: Set<String>) = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
}
