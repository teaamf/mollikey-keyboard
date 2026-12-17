package dev.mollikey.core

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.edit.Editing
import dev.mollikey.core.edit.PlacementRef
import dev.mollikey.core.validation.Validator
import org.junit.Assert.*
import org.junit.Test

class EditingTest {
    private val ws = Fixtures.builtIn

    @Test fun usageCountsPlacementsGroupsAndKeyboards() {
        val del = Editing.usage(ws, "delete")
        assertTrue(del.placements.size >= 5)                     // latin, symbols, emoji, hangul, arabic, aac
        assertTrue(del.groups.containsAll(listOf("latin", "symbols", "hangul")))
        assertEquals(ws.keyboards.map { it.id }.toSet(), del.keyboards)
        val q = Editing.usage(ws, "key-q")
        assertEquals(listOf("latin"), q.placements.map { it.groupId })
        assertTrue("french reaches key-q through its variant", "french" in q.keyboards)
    }

    @Test fun sharedEditChangesEveryPlacement() {
        val edited = Editing.setLabel(ws, "delete", "Del", "Delete key")
        val bundle = (Compiler.compile(edited) as CompileResult.Ok).bundle
        val labels = bundle.keyboards.flatMap { k -> k.groups.values.flatMap { g -> g.keys.filter { it.buttonId == "delete" } } }.map { it.base.presentation.text }.toSet()
        assertEquals(setOf("Del"), labels)
    }

    @Test fun detachCopyChangesOnlyThatPlacement() {
        val at = Editing.placementAt(ws, "latin", 2, 17)!!               // the ⌫ key in the Latin group
        val (detached, newId) = Editing.detachCopy(ws, at)
        val edited = Editing.setStyle(detached, newId, "#FFB00020", null)
        assertTrue(Validator.validate(edited).isActivatable)
        assertEquals("delete-copy", newId)
        assertEquals(1, Editing.usage(edited, newId).placements.size)
        assertEquals(Editing.usage(ws, "delete").placements.size - 1, Editing.usage(edited, "delete").placements.size)
        // A second detach picks a fresh id.
        val (_, second) = Editing.detachCopy(edited, Editing.placementAt(edited, "symbols", 2, 18)!!)
        assertEquals("delete-copy-2", second)
    }

    @Test fun detachCopyPreservesLanguageVariantOverrides() {
        val at = Editing.usage(ws, "key-a").placements.single()
        val overrides = ws.groupVariants.first { it.id == "latin-fr" }.overrides.filter { it.buttonId == "key-a" }
        assertTrue(overrides.isNotEmpty())
        val (detached, id) = Editing.detachCopy(ws, at)
        assertEquals(overrides.map { it.copy(buttonId = id) }, detached.groupVariants.first { it.id == "latin-fr" }.overrides.filter { it.buttonId == id })
        assertTrue(Validator.validate(detached).toString(), Validator.validate(detached).isActivatable)
        val before = (Compiler.compile(ws) as CompileResult.Ok).bundle.keyboard("french").groups.getValue("latin-fr").keys.first { it.row == 1 && it.column == 1 }
        val after = (Compiler.compile(detached) as CompileResult.Ok).bundle.keyboard("french").groups.getValue("latin-fr").keys.first { it.row == before.row && it.column == before.column }
        assertEquals(before.base, after.base)
    }

    @Test fun detachingOneRepeatedOccurrenceKeepsVariantOverridesForBothKeys() {
        val g = ws.groups.first { it.id == "latin" }
        val layout = ws.layouts.first { it.id == g.layoutId }
        val a = g.placements.first { it.buttonId == "key-a" }
        val repeated = ws.copy(groups = ws.groups.map { if (it.id == g.id) it.copy(placements = it.placements + a.copy(row = layout.rows)) else it },
            layouts = ws.layouts.map { if (it.id == layout.id) it.copy(rows = it.rows + 1) else it })
        val (detached, id) = Editing.detachCopy(repeated, Editing.placementAt(repeated, g.id, a.row, a.column)!!)
        val original = repeated.groupVariants.first { it.id == "latin-fr" }.overrides.filter { it.buttonId == "key-a" }
        val after = detached.groupVariants.first { it.id == "latin-fr" }.overrides
        assertEquals(original, after.filter { it.buttonId == "key-a" })
        assertEquals(original.map { it.copy(buttonId = id) }, after.filter { it.buttonId == id })
        assertTrue(Validator.validate(detached).toString(), Validator.validate(detached).isActivatable)
    }

    @Test fun styleOverrideIsSparseAndResettable() {
        val set = Editing.setStyle(ws, "key-q", "#FF123456", null)
        assertEquals(dev.mollikey.core.model.StyleProperties(background = "#FF123456"), set.buttons.first { it.id == "key-q" }.styleOverride)
        val explain = Compiler.explain(set, "english", "latin", "key-q")!!
        assertTrue(explain["style.background"]!!.contains("button 'key-q' override"))
        assertTrue(explain["style.foreground"]!!.startsWith("theme"))
        val reset = Editing.setStyle(set, "key-q", null, null)
        assertNull(reset.buttons.first { it.id == "key-q" }.styleOverride)
        assertEquals(ws, reset)
    }

    @Test fun editsNeverMutateTheInput() {
        val before = ws.copy()
        Editing.detachCopy(ws, PlacementRef("latin", 0)); Editing.setLabel(ws, "key-q", "Q", null)
        assertEquals(before, ws)
    }
}
