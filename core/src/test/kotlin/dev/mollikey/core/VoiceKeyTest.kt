package dev.mollikey.core

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.edit.CreationFlows
import dev.mollikey.core.edit.GroupEditing
import dev.mollikey.core.edit.KeyAction
import dev.mollikey.core.runtime.KeyboardSession
import org.junit.Assert.*
import org.junit.Test

/**
 * D73 (owner, 24 October): a recorded-voice key — a family's recording sent into the chat, words typed instead when the
 * app takes no recordings, and (on by default in the editor) played on this phone so the person pressing hears it.
 */
class VoiceKeyTest {
    private fun board(action: KeyAction): Pair<KeyboardSession, Pair<FakeEditor, FakePlatform>> {
        val (w, id) = CreationFlows.newKey(Fixtures.builtIn, "Hi", action)
        val ws = GroupEditing.replacePlacementButton(w, "aac-board", 0, 0, id)
        val bundle = (Compiler.compile(ws) as CompileResult.Ok).bundle
        val ed = FakeEditor(); val pf = FakePlatform()
        return KeyboardSession(bundle, "communication", ed, pf) to (ed to pf)
    }

    @Test fun playHereIsKeptAndReadBackAsTheSameEverydayAction() {
        val (w, id) = CreationFlows.newKey(Fixtures.builtIn, "Hi", KeyAction.SendRecording("audio-chime", "Hi grandma", playHere = true))
        val tap = w.buttons.single { it.id == id }.bindings.single().effectId
        assertEquals(KeyAction.SendRecording("audio-chime", "Hi grandma", playHere = true), KeyAction.of(w, w.effects.single { it.id == tap }))
        assertTrue(KeyAction.SendRecording("audio-chime", "", true).describe(w).contains("plays it here"))
    }

    @Test fun pressingPlaysItHereAndSendsOrTypesTheWords() {
        val (s, io) = board(KeyAction.SendRecording("audio-chime", "Hi grandma", playHere = true))
        val (ed, pf) = io
        s.tap("Hi")
        assertEquals("heard on this phone", listOf("audio-chime"), pf.played)
        assertEquals("this app takes no recordings: the words instead", "Hi grandma", ed.visible)
    }

    @Test fun withoutPlayHereItOnlySends() {
        val (s, io) = board(KeyAction.SendRecording("audio-chime", "Hi grandma", playHere = false))
        s.tap("Hi")
        assertTrue("nothing played here", io.second.played.isEmpty())
        assertEquals("Hi grandma", io.first.visible)
    }
}
