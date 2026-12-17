package dev.mollikey.core

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import org.junit.Assert.*
import org.junit.Test

/** FEATURES §34: "selected" and "disabled" are derived generically from a key's TAP action, and both styles are compiled. */
class KeyStatusTest {
    private fun workspace(): Workspace {
        val m = Fixtures.minimal()
        return m.copy(
            layouts = listOf(Layout("l", rows = 1, columns = 4)),
            groups = listOf(m.groups.single().copy(placements = m.groups.single().placements + Placement("pic", 0, 3))),
            buttons = m.buttons + Button("pic", presentation = Presentation("🖼", contentDescription = "Picture"),
                bindings = listOf(Binding(Trigger.TAP, "send-pic"))),
            effects = m.effects + Effect.DeliverAsset("send-pic", "pic-asset"),
            assets = listOf(Asset("pic-asset", AssetType.IMAGE, "image/png", "builtin/pic.png")),
            styleProfiles = listOf(StyleProfile("keys", normal = StyleProperties(background = "#FF222222"),
                selected = StyleProperties(background = "#FF0000AA"), disabled = StyleProperties(foreground = "#FF777777"))),
        ).let { ws -> ws.copy(groups = ws.groups.map { it.copy(styleProfileId = "keys") }) }
    }

    private fun session(ed: FakeEditor, pf: FakePlatform = FakePlatform(imageOk = true)): KeyboardSession {
        val r = Compiler.compile(workspace())
        assertTrue("$r", r is CompileResult.Ok)
        return KeyboardSession((r as CompileResult.Ok).bundle, "kb", ed, pf)
    }

    private fun KeyboardSession.key(id: String) = activeGroup.keys.single { it.buttonId == id }

    @Test fun selectedAndDisabledStylesAreCompiledNotDropped() {
        val s = session(FakeEditor())
        val face = s.face(s.key("shift"))
        assertEquals("#FF0000AA", face.selectedStyle.background)
        assertEquals("#FF777777", face.disabledStyle.foreground)
        assertEquals("#FF222222", face.style.background)
    }

    @Test fun setStateKeyIsSelectedWhenItsValueIsCurrent() {
        val s = session(FakeEditor())
        assertFalse(s.status(s.key("shift")).selected)
        assertTrue(s.trigger(s.key("shift"), Trigger.TAP))
        assertTrue(s.status(s.key("shift")).selected)
        assertFalse(s.status(s.key("del")).selected)
    }

    @Test fun contentKeyIsDisabledWhenTheFieldCannotAcceptItAndDoesNotRun() {
        val ed = FakeEditor().apply { acceptedMimeTypes = setOf("text/plain") }
        val pf = FakePlatform(imageOk = true)
        val s = session(ed, pf)
        assertTrue(s.status(s.key("pic")).disabled)
        assertFalse(s.trigger(s.key("pic"), Trigger.TAP))
        assertTrue(pf.images.isEmpty())
        assertEquals(listOf("This app can't receive that content"), pf.notices)
        assertFalse(s.status(s.key("a")).disabled)
    }

    @Test fun contentKeyIsEnabledWhenTheFieldAcceptsIt() {
        val ed = FakeEditor().apply { acceptedMimeTypes = setOf("image/png") }
        val pf = FakePlatform(imageOk = true)
        val s = session(ed, pf)
        assertFalse(s.status(s.key("pic")).disabled)
        assertTrue(s.trigger(s.key("pic"), Trigger.TAP))
        assertEquals(listOf("pic-asset"), pf.images)
    }

    @Test fun navigationAndLanguageChoicesAreSelectedWhenCurrent() {
        val s = Fixtures.session("communication")
        assertTrue(s.isCurrent(Effect.Navigate("n", s.state.groupId)))
        assertFalse(s.isCurrent(Effect.Navigate("n", "aac-emergency")))
        s.tap("Emergency")
        assertTrue(s.isCurrent(Effect.Navigate("n", "aac-emergency")))
        assertTrue(s.isCurrent(Effect.SetInputMethod("m", s.state.languageProfileId!!)))
        assertFalse(s.isAvailable(Effect.SetInputMethod("m", "no-such-profile")))
        assertFalse(s.isAvailable(Effect.Navigate("n", "no-such-group")))
    }

    @Test fun setKeyboardChoiceIsSelectedWhenCurrentAndDisabledWhenMissing() {
        val pf = FakePlatform()
        val s = Fixtures.session("english", FakeEditor(), pf)
        assertTrue(s.isCurrent(Effect.SetKeyboard("k", "english")))
        assertFalse(s.isCurrent(Effect.SetKeyboard("k", "french")))
        assertTrue(s.isAvailable(Effect.SetKeyboard("k", "french")))
        assertFalse(s.isAvailable(Effect.SetKeyboard("k", "no-such-keyboard")))
        assertFalse(s.runTool(Effect.SetKeyboard("k", "no-such-keyboard")))
        assertEquals(listOf("That keyboard is not available"), pf.notices)
    }
}
