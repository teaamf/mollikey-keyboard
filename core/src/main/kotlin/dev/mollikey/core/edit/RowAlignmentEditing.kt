package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/** Post-edit geometry policy. Coordinates stay integers; a half-cell centre refines all users of the shared grid. */
object RowAlignmentEditing {
    data class Location(val groupId: String, val row: Int, val column: Int)
    data class Result(val workspace: Workspace, private val locations: Map<Location, Location>) {
        fun location(groupId: String, row: Int, column: Int): Location =
            locations[Location(groupId, row, column)] ?: Location(groupId, row, column)
    }

    fun set(ws: Workspace, groupId: String, rows: Set<Int>, alignment: RowAlignment?): Workspace {
        val g = ws.groups.firstOrNull { it.id == groupId } ?: throw Refusal("That group no longer exists")
        val l = ws.layouts.firstOrNull { it.id == g.layoutId } ?: throw Refusal("That grid no longer exists")
        if (rows.isEmpty() || rows.any { it !in 0 until l.rows }) throw Refusal("Choose rows in this grid")
        val policies = g.rowAlignments.toMutableMap()
        rows.forEach { if (alignment == null) policies.remove(it) else policies[it] = alignment }
        return apply(ws.copy(groups = ws.groups.map { if (it.id == groupId) it.copy(rowAlignments = policies.toSortedMap()) else it }),
            setOf(groupId), mapOf(groupId to rows)).workspace
    }

    /** Labels, feedback and app settings must not reflow unrelated retained/imported groups. */
    fun afterEdit(before: Workspace, after: Workspace): Result {
        val oldGroups = before.groups.associateBy { it.id }
        val oldLayouts = before.layouts.associateBy { it.id }
        val layouts = after.layouts.associateBy { it.id }
        val selected = buildMap<String, Set<Int>> {
            for (g in after.groups) {
                if (g.rowAlignments.isEmpty()) continue
                val old = oldGroups[g.id] ?: continue // A new/copy/import keeps its authored positions.
                val a = oldLayouts[old.layoutId]; val b = layouts[g.layoutId]
                val gridChanged = !sameGrid(a, b)
                val rows = g.rowAlignments.keys.filter { row ->
                    old.rowAlignments[row] != g.rowAlignments[row] || gridChanged || !sameRow(old, g, row, a, b)
                }.toSet()
                if (rows.isNotEmpty()) put(g.id, rows)
            }
        }
        return apply(after, selected.keys, selected)
    }

    /** Copies keep authored positions. A proportional lattice refinement is not another group's geometry edit. */
    private fun sameGrid(a: Layout?, b: Layout?): Boolean {
        if (a == null || b == null) return false
        if (a.columnScale !in setOf(1, 2, 4) || b.columnScale !in setOf(1, 2, 4)) return false
        if (a.columns.toLong() * b.columnScale != b.columns.toLong() * a.columnScale) return false
        // Grid identity and the new-key width reference do not change existing geometry.
        return a.copy(id = b.id, columns = b.columns, columnScale = b.columnScale, keyWidthUnit = b.keyWidthUnit) == b
    }

    private fun sameRow(before: Group, after: Group, row: Int, a: Layout?, b: Layout?): Boolean {
        if (a == null || b == null) return false
        // Include tall obstacles in every row they cover. Key identity is not geometry: detaching a key stays put.
        fun places(group: Group) = group.placements.filter { row >= it.row && row.toLong() < it.row.toLong() + it.rowSpan }
            .sortedWith(compareBy({ it.row }, { it.column }, { it.rowSpan }, { it.columnSpan }))
        val old = places(before); val current = places(after)
        return old.size == current.size && old.zip(current).all { (p, q) ->
            p.row == q.row && p.rowSpan == q.rowSpan &&
                p.column.toLong() * b.columnScale == q.column.toLong() * a.columnScale &&
                p.columnSpan.toLong() * b.columnScale == q.columnSpan.toLong() * a.columnScale
        }
    }

    /** Only editing invokes this policy. The runtime draws the saved placements; a drag preview never saves it. */
    fun apply(ws: Workspace, groupIds: Set<String>? = null, rowsByGroup: Map<String, Set<Int>>? = null): Result {
        if (ws.groups.none { it.rowAlignments.isNotEmpty() && (groupIds == null || it.id in groupIds) &&
                (rowsByGroup == null || it.id in rowsByGroup) }) return Result(ws, emptyMap())
        var current = ws
        // At most two refinements per grid (1 -> 2 -> 4). Recheck every policy after a shared refinement.
        while (true) {
            var refine: String? = null
            val groups = current.groups.map { g ->
                if (g.rowAlignments.isEmpty() || (groupIds != null && g.id !in groupIds) ||
                    (rowsByGroup != null && g.id !in rowsByGroup) || refine != null) g else {
                    val l = current.layouts.firstOrNull { it.id == g.layoutId } ?: throw Refusal("That grid no longer exists")
                    val aligned = align(g, l, rowsByGroup?.get(g.id))
                    if (aligned == null) { refine = l.id; g } else g.copy(placements = aligned)
                }
            }
            val layoutId = refine
            if (layoutId == null) { current = current.copy(groups = groups); break }
            current = refine(current, layoutId)
        }
        val originals = ws.groups.associateBy { it.id }
        val locations = buildMap {
            current.groups.forEach { g ->
                originals[g.id]?.placements?.zip(g.placements)?.forEach { (before, after) ->
                    put(Location(g.id, before.row, before.column), Location(g.id, after.row, after.column))
                }
            }
        }
        return Result(current.copy(groups = current.groups.map { g ->
            if (g.placements == originals[g.id]?.placements) g
            else g.copy(placements = g.placements.sortedWith(compareBy({ it.row }, { it.column })))
        }), locations)
    }

    /** Null: the exact centre needs half of a current column. Tall keys are fixed obstacles, not movable row keys. */
    private fun align(g: Group, l: Layout, rows: Set<Int>?): List<Placement>? {
        if (l.rows !in 1..30 || l.columnScale !in setOf(1, 2, 4) || l.columns !in 1..30 * l.columnScale)
            throw Refusal("That grid has an unsupported size")
        if (g.rowAlignments.keys.any { it !in 0 until l.rows }) throw Refusal("Alignment refers to a row outside this grid")
        g.placements.forEachIndexed { i, p ->
            if (p.row < 0 || p.column < 0 || p.rowSpan < 1 || p.columnSpan < 1 ||
                p.row.toLong() + p.rowSpan > l.rows || p.column.toLong() + p.columnSpan > l.columns)
                throw Refusal("A key is outside this grid")
            if (g.placements.take(i).any { q -> p.row < q.row + q.rowSpan && q.row < p.row + p.rowSpan &&
                    p.column < q.column + q.columnSpan && q.column < p.column + p.columnSpan })
                throw Refusal("Keys must not overlap before alignment")
        }
        val result = g.placements.toMutableList()
        for ((row, policy) in g.rowAlignments.toSortedMap()) {
            if (rows != null && row !in rows) continue
            val obstacles = g.placements.filter { it.rowSpan > 1 && row in it.row until it.row + it.rowSpan }.sortedBy { it.column }
            val starts = listOf(0) + obstacles.map { it.column + it.columnSpan }
            val ends = obstacles.map { it.column } + l.columns
            for ((start, end) in starts.zip(ends)) {
                val keys = g.placements.withIndex().filter { (_, p) -> p.row == row && p.rowSpan == 1 && p.column >= start && p.column + p.columnSpan <= end }
                    .sortedBy { it.value.column }
                if (keys.isEmpty()) continue
                val free = end - start - keys.sumOf { it.value.columnSpan }
                if (policy == RowAlignment.CENTRE && free % 2 != 0) return null
                val fromStart = when (policy) {
                    RowAlignment.CENTRE -> free / 2
                    RowAlignment.LEFT -> if (l.horizontalDirection == HorizontalDirection.LTR) 0 else free
                    RowAlignment.RIGHT -> if (l.horizontalDirection == HorizontalDirection.LTR) free else 0
                }
                var cursor = start + fromStart
                for ((index, p) in keys) { result[index] = p.copy(column = cursor); cursor += p.columnSpan }
            }
        }
        return result
    }

    internal fun refine(ws: Workspace, layoutId: String): Workspace {
        val l = ws.layouts.first { it.id == layoutId }
        if (l.columnScale >= 4) throw Refusal("Exact centring needs a finer grid than this layout supports")
        val owned = Packs.owned(ws)
        if (ObjectRef(Kind.LAYOUT, layoutId) in owned || ws.groups.any { it.layoutId == layoutId && ObjectRef(Kind.GROUP, it.id) in owned })
            throw Refusal("Make this grid its own before refining a pack's grid")
        return ws.copy(
            layouts = ws.layouts.map { if (it.id == layoutId) it.copy(columns = it.columns * 2, columnScale = it.columnScale * 2,
                keyWidthUnit = it.keyWidthUnit?.times(2)) else it },
            groups = ws.groups.map { g -> if (g.layoutId != layoutId) g else g.copy(placements = g.placements.map {
                it.copy(column = it.column * 2, columnSpan = it.columnSpan * 2)
            }) },
        )
    }
}
