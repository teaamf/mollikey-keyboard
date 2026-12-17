package dev.mollikey.core

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.edit.CreationFlows
import dev.mollikey.core.edit.CreationFlows.GroupChoice
import dev.mollikey.core.edit.CreationFlows.KeyChoice
import dev.mollikey.core.edit.Refusal
import dev.mollikey.core.edit.KeyAction
import dev.mollikey.core.model.*
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Test

/** D43: every "New …" flow is one edit that leaves the draft activatable, from the top or from the bottom. */
class CreationFlowsTest {
    private val base = Templates.workspace()
    private fun ok(ws: Workspace) = assertTrue(Compiler.compile(ws).let { it is CompileResult.Ok || error((it as CompileResult.Rejected).report.errors.toString()) })

    @Test fun aKeyIsMadeOnItsOwnWithWhatItDoes() {
        val (ws, id) = CreationFlows.newKey(base, "Hello", KeyAction.TypeText("hello"))
        ok(ws)
        val b = ws.buttons.single { it.id == id }
        assertEquals("Hello", b.presentation.text)
        val tap = b.bindings.single { it.trigger == Trigger.TAP }
        assertEquals("hello", (ws.effects.single { it.id == tap.effectId } as Effect.CommitText).text)
        assertTrue("in no group yet", ws.groups.none { g -> g.placements.any { it.buttonId == id } })
    }

    @Test fun fromTheTopAKeyboardNeedsNoExistingObject() {
        val (ws, kid) = CreationFlows.newKeyboard(base, "My board", GroupChoice.New("Main", 2, 3, KeyChoice.New("Hi", KeyAction.TypeText("hi"))))
        ok(ws)
        val k = ws.keyboards.single { it.id == kid }
        val g = ws.groups.single { it.id == k.groupIds.single() }
        val key = ws.buttons.single { it.id == g.placements.single().buttonId }
        assertEquals("Main", g.name); assertEquals("Hi", key.presentation.text)
        val layout = ws.layouts.single { it.id == g.layoutId }
        assertEquals(2 to 3, layout.rows to layout.columns)
        val before = base.keyboards.map { it.id } + base.groups.map { it.id } + base.buttons.map { it.id } + base.layouts.map { it.id }
        assertTrue("built only new objects", listOf(kid, g.id, key.id, layout.id).none { it in before })
    }

    @Test fun fromTheBottomAnExistingKeyIsReused() {
        val (w1, keyId) = CreationFlows.newKey(base, "Yes", KeyAction.TypeText("yes"))
        val (w2, gid) = CreationFlows.newGroup(w1, "Answers", 1, 2, KeyChoice.Existing(keyId))
        val (w3, _) = CreationFlows.newKeyAt(w2, "No", KeyAction.TypeText("no"), gid, 0, 1)
        val (w4, kid) = CreationFlows.newKeyboard(w3, "Answers board", GroupChoice.Existing(gid))
        ok(w4)
        assertEquals("the group reuses the key, no copy", keyId, w4.groups.single { it.id == gid }.placements.single { it.column == 0 }.buttonId)
        assertEquals(1, w4.buttons.count { it.id == keyId })
        assertEquals(2, w4.groups.single { it.id == gid }.placements.size)
        assertEquals(listOf(gid), w4.keyboards.single { it.id == kid }.groupIds)
    }

    @Test fun badRequestsAreRefusedNotHalfDone() {
        assertThrows(Refusal::class.java) { CreationFlows.newKey(base, " ", KeyAction.Nothing) }
        assertThrows(Refusal::class.java) { CreationFlows.newGroup(base, "", 2, 2, KeyChoice.New("A", KeyAction.Nothing)) }
        assertThrows(Refusal::class.java) { CreationFlows.newKeyboard(base, "", GroupChoice.Existing(base.groups.first().id)) }
    }
}
