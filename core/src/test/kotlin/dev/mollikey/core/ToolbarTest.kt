package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.edit.Copying
import dev.mollikey.core.model.*
import dev.mollikey.core.model.Trigger
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import dev.mollikey.core.validation.Validator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** D50: the bar's toolbar is an ordinary group; voice typing hands over to the phone; old drafts get it once. */
class ToolbarTest {
    @get:Rule val tmp = TemporaryFolder()
    private val base = Templates.workspace()

    @Test fun theToolbarIsAnOrdinaryGroupCompiledWithTheKeyboard() {
        val b = (Compiler.compile(base) as CompileResult.Ok).bundle
        val english = b.keyboard("english")
        assertEquals("toolbar", english.toolbarGroupId)
        val keys = english.groups.getValue("toolbar").keys
        assertEquals(listOf("More", "Undo", "Redo", "Copy", "Cut", "Paste", "Voice typing"), keys.map { it.base.presentation.spokenLabel })
        assertFalse("the toolbar is not one of the keyboard's own groups to switch between", "toolbar" in english.navigableGroupIds)
    }

    @Test fun aKeyboardOfYourOwnGetsAToolbarOfItsOwn() {
        val (w1, kid) = dev.mollikey.core.edit.CreationFlows.newKeyboard(base, "Mine",
            dev.mollikey.core.edit.CreationFlows.GroupChoice.New("Main", 2, 2, dev.mollikey.core.edit.CreationFlows.KeyChoice.New("a", dev.mollikey.core.edit.KeyAction.TypeText("a"))))
        val (w2, gid) = dev.mollikey.core.edit.CreationFlows.newToolbar(w1, kid)
        assertEquals(gid, w2.keyboards.single { it.id == kid }.toolbarGroupId)
        val b = (Compiler.compile(w2) as CompileResult.Ok).bundle
        assertEquals(listOf("More", "Undo", "Redo", "Copy", "Cut", "Paste", "Voice typing"),
            b.keyboard(kid).groups.getValue(gid).keys.sortedBy { it.column }.map { it.base.presentation.spokenLabel })
    }

    @Test fun aMissingToolbarGroupIsReported() {
        val ws = base.copy(keyboards = base.keyboards.map { if (it.id == "english") it.copy(toolbarGroupId = "nope") else it })
        val errors = Validator.validate(ws).errors
        assertTrue(errors.toString(), errors.any { "nope" in it.message })
    }

    @Test fun aCopiedKeyboardHasItsOwnToolbar() {
        val (ws, id) = Copying.copyKeyboard(base, "english", "Mine")
        val mine = ws.keyboards.single { it.id == id }
        assertNotNull(mine.toolbarGroupId); assertNotEquals("toolbar", mine.toolbarGroupId)
        assertTrue(ws.groups.any { it.id == mine.toolbarGroupId })
        assertTrue(Compiler.compile(ws) is CompileResult.Ok)
    }

    @Test fun voiceTypingHandsOverToThePhoneAndSaysSoWhenThereIsNone() {
        val b = (Compiler.compile(base) as CompileResult.Ok).bundle
        class Phone(var hasVoice: Boolean) : FakePlatform() {
            var handedOver = 0
            override val voiceInputAvailable get() = hasVoice
            override fun switchToVoiceInput(): Boolean { handedOver++; return true }
        }
        val phone = Phone(hasVoice = true)
        // Speech is off in password fields (SEC-002): the voice key is unavailable there even with a voice keyboard.
        val inPassword = KeyboardSession(b, "english", FakeEditor(isSensitive = true), phone)
        val voiceKey = b.keyboard("english").groups.getValue("toolbar").keys.single { it.base.presentation.spokenLabel == "Voice typing" }
        assertTrue(inPassword.status(voiceKey).disabled); assertFalse(inPassword.trigger(voiceKey, Trigger.TAP)); assertEquals(0, phone.handedOver)
        val s = KeyboardSession(b, "english", FakeEditor(), phone)
        val voice = b.keyboard("english").groups.getValue("toolbar").keys.single { it.base.presentation.spokenLabel == "Voice typing" }
        assertTrue(s.trigger(voice, Trigger.TAP)); assertEquals(1, phone.handedOver)
        phone.hasVoice = false
        assertTrue("unavailable without a voice keyboard", s.status(voice).disabled)
        assertFalse(s.trigger(voice, Trigger.TAP)); assertEquals(1, phone.handedOver)
        assertTrue(phone.notices.last(), "Voice typing" in phone.notices.last())
    }

    /** A draft saved before the toolbar existed gets it once; a toolbar the author then removes stays removed. */
    @Test fun anOlderDraftGetsTheToolbarOnceAndARemovalSticks() {
        val old = base.copy(schemaVersion = 1, keyboards = base.keyboards.map { it.copy(toolbarGroupId = null) },
            groups = base.groups.filter { it.id != "toolbar" }, layouts = base.layouts.filter { it.id != "toolbar" },
            buttons = base.buttons.filter { !it.id.startsWith("tool-") }, effects = base.effects.filter { !it.id.startsWith("tool-") })
        val store = GenerationStore(tmp.root)
        store.saveDraft(Codec.encode(old).replace("\"schemaVersion\": 2", "\"schemaVersion\": 1").replace("\"schemaVersion\":2", "\"schemaVersion\":1"))
        val s = LocalConfigurationService(store) { Templates.workspace() }
        val d = s.draft()
        assertTrue(d.notes.toString(), d.notes.any { "dynamic bar" in it })
        assertTrue(d.workspace!!.keyboards.all { it.toolbarGroupId == "toolbar" })
        // The author removes the English keyboard's toolbar: loading again doesn't bring it back.
        s.edit { w -> w.copy(keyboards = w.keyboards.map { if (it.id == "english") it.copy(toolbarGroupId = null) else it }) }
        val again = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }.draft()
        assertNull(again.workspace!!.keyboards.single { it.id == "english" }.toolbarGroupId)
        assertTrue(again.notes.none { "dynamic bar" in it })
    }
}
