package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.model.*
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** D54, D57: the tools panel's steps. One tap changes the bar; a built-in bar is changed in place; nothing is copied. */
class BarEditingTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun EditResult.ok(): EditResult.Applied = this as? EditResult.Applied ?: error("expected Applied, got $this")
    private fun LocalConfigurationService.toolKeys(kb: String) = barTools(kb).map { it.second?.key }

    @Test fun addingToABuiltInKeyboardsBarChangesThatBarInPlace() {
        val s = svc()
        val before = s.draft().workspace!!
        val bar = before.keyboards.first { it.id == "english" }.toolbarGroupId!!
        val sharing = before.keyboards.filter { it.toolbarGroupId == bar }.map { it.id }
        assertEquals("no new keyboard", "english", s.addBarTool("english", "select-all").ok().createdId)
        val ws = s.draft().workspace!!
        assertEquals("no keyboard was made", before.keyboards.map { it.id }, ws.keyboards.map { it.id })
        assertEquals("no group was copied", before.groups.size, ws.groups.size)
        assertEquals(BarTools.defaults + "select-all", s.toolKeys("english"))
        for (k in sharing) assertEquals("a shared bar changes everywhere: $k", BarTools.defaults + "select-all", s.toolKeys(k))
        assertTrue("the bar now counts as changed", ObjectRef(Kind.GROUP, bar) in s.editedBuiltIns())
        assertEquals("compiles and shows the new tool's symbol", "select-all",
            s.draft().bundle!!.keyboard("english").let { k -> k.groups.getValue(k.toolbarGroupId!!).keys.maxBy { it.column } }.base.presentation.symbol)
    }

    @Test fun removingATool() {
        val s = svc()
        s.addBarTool("english", "select-all").ok()
        val keysBefore = s.draft().workspace!!.buttons.size
        val at = s.toolKeys("english").indexOf("select-all")
        s.removeBarTool("english", at).ok()
        assertEquals(BarTools.defaults, s.toolKeys("english"))
        assertEquals("the removed key, used nowhere else, is gone", keysBefore - 1, s.draft().workspace!!.buttons.size)
        val layout = s.draft().workspace!!.let { ws -> ws.layouts.first { it.id == ws.groups.first { g -> g.id == ws.keyboards.first { it.id == "english" }.toolbarGroupId }.layoutId } }
        assertEquals("the grid shrinks", BarTools.defaults.size, layout.columns)
        assertTrue("back as the app ships it: nothing counts as changed", s.editedBuiltIns().isEmpty())
        s.undo()
        assertTrue("undo brings it back", "select-all" in s.toolKeys("english"))
    }

    @Test fun aPacksKeyboardIsStillMadeYourOwnFirst() {
        val ws = Templates.workspace()
        val own = dev.mollikey.core.edit.BarEditing.ownBar(ws, "english", setOf(ObjectRef(Kind.KEYBOARD, "english"), ObjectRef(Kind.GROUP, ws.keyboards.first { it.id == "english" }.toolbarGroupId!!)))
        assertTrue(own.madeKeyboard)
        assertNotEquals("english", own.keyboardId)
        assertEquals("the read-only bar was copied", ws.groups.size + 1, own.workspace.groups.size)
    }
}
