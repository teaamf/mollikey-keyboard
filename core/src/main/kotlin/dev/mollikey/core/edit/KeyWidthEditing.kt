package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/** Ordinary key widths are explicit geometry metadata, never inferred from key IDs or a changing modal span. */
object KeyWidthEditing {
    fun unit(layout: Layout): Int = layout.keyWidthUnit ?: layout.columnScale

    /** Half-column numerator of one ordinary editing step. Preserve odd imported spans on finer lattices. */
    fun stepInHalfColumns(layout: Layout, group: Group): Int {
        val usual = unit(layout)
        if (usual !in 1..120) return 2 // Invalid drafts remain readable without division by zero.
        return if (group.placements.any { (it.columnSpan * 2) % usual != 0 }) 2 else usual
    }

    fun minimum(layout: Layout, placement: Placement): Int = minOf(placement.columnSpan, unit(layout).coerceAtLeast(1))

    /** Refine and resize in one command/history entry. An unrepresentable or blocked change publishes nothing. */
    fun resize(ws: Workspace, groupId: String, row: Int, column: Int, rowSpan: Int, halfColumns: Int): GroupEditing.Arrangement {
        val g = ws.groups.firstOrNull { it.id == groupId } ?: throw Refusal("That group no longer exists")
        val l = ws.layouts.firstOrNull { it.id == g.layoutId } ?: throw Refusal("That grid no longer exists")
        if (l.columnScale !in setOf(1, 2, 4) || l.rows !in 1..30 || l.columns !in 1..30 * l.columnScale || unit(l) !in 1..l.columns)
            throw Refusal("That grid has an unsupported size or key width")
        val p = g.placements.firstOrNull { row in it.row until it.row + it.rowSpan && column in it.column until it.column + it.columnSpan }
            ?: throw Refusal("There is no key there")
        if (halfColumns < minimum(l, p) * 2 || halfColumns > l.columns * 2)
            throw Refusal("A new width must fit this grid and be at least an ordinary key wide")
        if (halfColumns % 2 == 0) return GroupEditing.resizeWithLocation(ws, groupId, row, column, rowSpan, halfColumns / 2)
        if (l.columnScale >= 4) throw Refusal("Half-key resizing needs a finer grid than this layout supports")
        val refined = RowAlignmentEditing.refine(ws, l.id)
        return GroupEditing.resizeWithLocation(refined, groupId, row, column * 2, rowSpan, halfColumns)
    }

    /** A selected reference avoids numeric column arithmetic on older/custom grids. All layout users share it. */
    fun useAsUnit(ws: Workspace, groupId: String, row: Int, column: Int): Workspace {
        val g = ws.groups.firstOrNull { it.id == groupId } ?: throw Refusal("That group no longer exists")
        val l = ws.layouts.firstOrNull { it.id == g.layoutId } ?: throw Refusal("That grid no longer exists")
        val p = g.placements.firstOrNull { row in it.row until it.row + it.rowSpan && column in it.column until it.column + it.columnSpan }
            ?: throw Refusal("There is no key there")
        if (p.columnSpan !in 1..l.columns) throw Refusal("That key has an invalid width")
        if (ObjectRef(Kind.LAYOUT, l.id) in Packs.owned(ws)) throw Refusal("Make this grid its own before changing a pack's grid")
        return ws.copy(layouts = ws.layouts.map { if (it.id == l.id) it.copy(keyWidthUnit = p.columnSpan) else it })
    }

    fun resetUnit(ws: Workspace, layoutId: String): Workspace {
        if (ws.layouts.none { it.id == layoutId }) throw Refusal("That grid no longer exists")
        if (ObjectRef(Kind.LAYOUT, layoutId) in Packs.owned(ws)) throw Refusal("Make this grid its own before changing a pack's grid")
        return ws.copy(layouts = ws.layouts.map { if (it.id == layoutId) it.copy(keyWidthUnit = null) else it })
    }
}
