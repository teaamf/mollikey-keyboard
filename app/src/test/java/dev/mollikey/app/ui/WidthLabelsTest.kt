package dev.mollikey.app.ui

import dev.mollikey.core.model.Group
import dev.mollikey.core.model.Placement
import org.junit.Assert.assertEquals
import org.junit.Test

class WidthLabelsTest {
    @Test fun firstCoarseHalfStepChangesTheWholeNumberByOne() {
        val p = Placement("a", 0, 0)
        val coarse = Group("g", layoutId = "l", placements = listOf(p, p.copy(column = 2), p.copy(column = 4)))
        assertEquals("Width: 2 (the usual)", keyWidthWords(coarse, p, 1, unitsPerColumn = 2))
        val refined = coarse.copy(placements = coarse.placements.map { it.copy(column = it.column * 2, columnSpan = 2) })
        assertEquals("Width: 3 · usual key: 2", keyWidthWords(refined, p.copy(columnSpan = 3), 2, unitsPerColumn = 2))
        assertEquals("Width: 2 (the usual)", keyWidthWords(refined, p.copy(columnSpan = 2), 2, unitsPerColumn = 2))
    }
    @Test fun wholeUnitLabelsKeepTheirUsualWidthAndOneStepIncrementAfterRefinement() {
        val normal = Placement("a", 0, 0, columnSpan = 4)
        val wide = Placement("b", 0, 4, columnSpan = 6)
        val group = Group("g", layoutId = "l", placements = listOf(normal, normal.copy(column = 10), wide))
        assertEquals("Width: 2 (the usual)", keyWidthWords(group, normal, 2))
        assertEquals("Width: 3 · usual key: 2", keyWidthWords(group, wide, 2))
        assertEquals("Width: 4 · usual key: 2", keyWidthWords(group, wide.copy(columnSpan = 8), 2))
        val legacy = group.copy(placements = group.placements.map { it.copy(columnSpan = it.columnSpan / 2) })
        assertEquals("Width: 3 · usual key: 2", keyWidthWords(legacy, wide.copy(columnSpan = 3)))
        assertEquals("Width: 5 · usual key: 4", keyWidthWords(group, wide.copy(columnSpan = 5), 2))
    }
}
