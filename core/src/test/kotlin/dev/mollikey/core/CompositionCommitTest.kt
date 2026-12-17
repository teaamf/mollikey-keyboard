package dev.mollikey.core

import dev.mollikey.core.model.Asset
import dev.mollikey.core.model.AssetType
import dev.mollikey.core.model.CommunicationPayload
import dev.mollikey.core.model.CursorDirection
import dev.mollikey.core.model.DeliveryPolicy
import dev.mollikey.core.model.Effect
import dev.mollikey.core.model.InputMethodKind
import dev.mollikey.core.model.TextRule
import dev.mollikey.core.model.Trigger
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.runtime.EditorPort
import dev.mollikey.core.runtime.KeyboardSession
import org.junit.Assert.assertEquals
import org.junit.Test

class CompositionCommitTest {
    private class Editor(val host: FakeEditor = FakeEditor()) : EditorPort by host {
        val attempted = mutableListOf<String>()
        val operations = mutableListOf<String>()
        var refuse = true

        override fun beginBatch() { operations += "begin" }
        override fun endBatch() { operations += "end" }
        override fun commitText(text: String): Boolean {
            operations += "commit"
            attempted += text
            return !refuse && host.commitText(text)
        }
        override fun setComposingText(text: String) {
            operations += "setComposing"
            host.setComposingText(text)
        }
    }

    @Test fun aRefusedSeparatorPreservesTheHighlightedCandidateAndOneShotForRetry() {
        val editor = Editor()
        val session = KeyboardSession(Fixtures.bundle, "chinese-pinyin", editor, FakePlatform())
        session.type("ni")
        session.runTool(Effect.CandidateNext("next"))
        session.tap("⇧")
        val preferred = session.engine.candidates[1]
        assertEquals(1, session.highlightedCandidate)

        session.tap("Space")
        assertEquals(listOf(preferred), editor.attempted)
        assertEquals("ni", editor.host.composing)
        assertEquals("ni", session.engine.composing)
        assertEquals(1, session.highlightedCandidate)
        assertEquals("upper", session.state.values["case"])
        assertEquals("", editor.host.committed.toString())

        editor.refuse = false
        session.tap("Space")
        assertEquals(listOf(preferred, preferred), editor.attempted)
        assertEquals(preferred, editor.host.visible)
        assertEquals("", session.engine.composing)
        assertEquals("lower", session.state.values["case"])
    }

    @Test fun candidateStripRetainsPendingInputAndHighlightOnRefusal() {
        verifyPartialPinyinCandidate(authoredKey = false)
    }

    @Test fun authoredCandidateActionRetainsPendingInputAndOneShotOnRefusal() {
        verifyPartialPinyinCandidate(authoredKey = true)
    }

    private fun verifyPartialPinyinCandidate(authoredKey: Boolean) {
        val editor = Editor()
        val choose = Effect.SelectHighlightedCandidate("audit-select-highlighted")
        val bundle = Fixtures.bundle.copy(effects = Fixtures.bundle.effects + (choose.id to choose))
        val session = KeyboardSession(bundle, "chinese-pinyin", editor, FakePlatform())
        session.type("nihao")
        val candidates = session.engine.candidates.toList()
        val partial = candidates.indexOf("你")
        check(partial > 0)
        repeat(partial) { session.runTool(Effect.CandidateNext("audit-next-candidate")) }
        session.tap("⇧")
        assertEquals(partial, session.highlightedCandidate)
        assertEquals("upper", session.state.values["case"])
        val example = session.activeGroup.keys.first()
        val key = example.copy(base = example.base.copy(bindings = mapOf(Trigger.TAP to choose.id)), variants = emptyList())

        fun select() {
            if (authoredKey) session.trigger(key, Trigger.TAP) else session.selectCandidate(partial)
        }
        editor.operations.clear()
        select()
        assertEquals(listOf("begin", "commit", "end"), editor.operations)
        assertEquals(listOf("你"), editor.attempted)
        assertEquals("", editor.host.committed.toString())
        assertEquals("nihao", editor.host.composing)
        assertEquals("nihao", session.engine.composing)
        assertEquals(candidates, session.engine.candidates)
        assertEquals(partial, session.highlightedCandidate)
        assertEquals("upper", session.state.values["case"])

        editor.refuse = false
        editor.operations.clear()
        select()
        assertEquals(listOf("begin", "commit", "setComposing", "end"), editor.operations)
        assertEquals(listOf("你", "你"), editor.attempted)
        assertEquals("你", editor.host.committed.toString())
        assertEquals("hao", editor.host.composing)
        assertEquals("hao", session.engine.composing)
        assertEquals(0, session.highlightedCandidate)
        assertEquals("lower", session.state.values["case"])
    }

    @Test fun hangulKeepsTheUncommittedSyllableWhenTheNextTokenIsRefused() {
        val editor = Editor()
        val session = KeyboardSession(Fixtures.bundle, "korean", editor, FakePlatform())
        session.type("ㄷㅏㄹㄱ")
        assertEquals("닭", session.engine.composing)
        session.tap("ㅏ")
        assertEquals(listOf("달"), editor.attempted)
        assertEquals("", editor.host.committed.toString())
        assertEquals("닭", editor.host.composing)
        assertEquals("닭", session.engine.composing)

        editor.refuse = false
        session.tap("ㅏ")
        assertEquals("달", editor.host.committed.toString())
        assertEquals("가", editor.host.composing)
        assertEquals("가", session.engine.composing)
    }

    @Test fun aRefusedRawFlushStopsTheRequestedMoveAndCanBeRetried() {
        val editor = Editor()
        val session = KeyboardSession(Fixtures.bundle, "chinese-pinyin", editor, FakePlatform())
        val move = Effect.MoveCursor("audit-move-right", CursorDirection.RIGHT)
        session.type("ni")
        session.runTool(move)
        assertEquals(listOf("ni"), editor.attempted)
        assertEquals(emptyList<CursorDirection>(), editor.host.moves)
        assertEquals("ni", editor.host.composing)
        assertEquals("ni", session.engine.composing)

        editor.refuse = false
        session.runTool(move)
        assertEquals(listOf("ni", "ni"), editor.attempted)
        assertEquals(listOf(CursorDirection.RIGHT), editor.host.moves)
        assertEquals("ni", editor.host.committed.toString())
        assertEquals("", session.engine.composing)
    }

    @Test fun aFailedCursorMoveNeverReplaysAnAlreadyAcceptedCommit() {
        val editor = Editor().apply { refuse = false }
        var allowMove = false
        val port = object : EditorPort by editor {
            override fun moveCursor(direction: CursorDirection) = allowMove && editor.host.moveCursor(direction)
        }
        val session = KeyboardSession(Fixtures.bundle, "chinese-pinyin", port, FakePlatform())
        val move = Effect.MoveCursor("move-right", CursorDirection.RIGHT)
        session.type("ni")
        assertEquals(false, session.runTool(move))
        assertEquals("ni", editor.host.visible)
        assertEquals("", session.engine.composing)

        allowMove = true
        assertEquals(true, session.runTool(move))
        assertEquals(listOf("ni"), editor.attempted)
        assertEquals(listOf(CursorDirection.RIGHT), editor.host.moves)
        assertEquals("ni", editor.host.visible)
    }

    @Test fun aLiteralAndThePendingRawTextAreCommittedTogether() {
        val editor = Editor()
        val session = KeyboardSession(Fixtures.bundle, "chinese-pinyin", editor, FakePlatform())
        val punctuation = Effect.CommitText("literal-punctuation", "!")
        session.type("ni")
        assertEquals(false, session.runTool(punctuation))
        assertEquals(listOf("ni!"), editor.attempted)
        assertEquals("ni", editor.host.composing)
        assertEquals("ni", session.engine.composing)

        editor.refuse = false
        assertEquals(true, session.runTool(punctuation))
        assertEquals(listOf("ni!", "ni!"), editor.attempted)
        assertEquals("ni!", editor.host.visible)
        assertEquals("", session.engine.composing)
    }

    @Test fun refusingTheRawFlushPreventsSwitchingInputMethods() {
        val editor = Editor()
        val session = KeyboardSession(Fixtures.bundle, "chinese-pinyin", editor, FakePlatform())
        val toEnglish = Effect.SetInputMethod("input-en", "en")
        session.type("ni")
        assertEquals(false, session.runTool(toEnglish))
        assertEquals("zh-pinyin", session.state.languageProfileId)
        assertEquals("ni", editor.host.composing)

        editor.refuse = false
        assertEquals(true, session.runTool(toEnglish))
        assertEquals("en", session.state.languageProfileId)
        assertEquals(listOf("ni", "ni"), editor.attempted)
        session.tap("a")
        assertEquals("nia", editor.host.visible)
    }

    @Test fun refusedPayloadTextLeavesTheIndependentPictureDeliveryAvailable() {
        val picture = Asset("fixture-picture", AssetType.IMAGE, "image/png", "builtin/fixture.png")
        val policy = DeliveryPolicy("fixture-policy", commitText = true, commitImage = true)
        val payload = CommunicationPayload("fixture-payload", text = "word", imageAssetId = picture.id,
            deliveryPolicyId = policy.id)
        val base = Fixtures.bundle
        val bundle = base.copy(assets = base.assets + (picture.id to picture),
            deliveryPolicies = base.deliveryPolicies + (policy.id to policy), payloads = base.payloads + (payload.id to payload))
        val editor = Editor()
        val platform = FakePlatform(imageOk = true)
        val session = KeyboardSession(bundle, "chinese-pinyin", editor, platform)
        session.type("ni")

        assertEquals(true, session.runTool(Effect.DeliverCommunicationPayload("deliver", payload.id)))
        assertEquals(listOf("niword"), editor.attempted)
        assertEquals(listOf(picture.id), platform.images)
        assertEquals("ni", editor.host.composing)
        assertEquals("ni", session.engine.composing)
    }

    @Test fun romajiKeepsTheRawInputNeededByBackspaceAfterARefusal() {
        val editor = Editor()
        val session = KeyboardSession(Fixtures.bundle, "japanese-romaji", editor, FakePlatform())
        session.type("kan")
        val candidates = session.engine.candidates.toList()
        session.tap("Space")
        assertEquals(listOf("かん"), editor.attempted)
        assertEquals("かn", editor.host.composing)
        assertEquals(candidates, session.engine.candidates)

        session.tap("⌫")
        assertEquals("か", editor.host.composing)
        assertEquals(listOf("か", "カ", "ka"), session.engine.candidates)
        editor.refuse = false
        session.tap("Space")
        assertEquals(listOf("かん", "か"), editor.attempted)
        assertEquals("か", editor.host.visible)
    }

    @Test fun anEmptyRuleCandidateReplacesVisiblePreEditOnlyWhenAccepted() {
        val base = Fixtures.builtIn
        val workspace = base.copy(languageProfiles = base.languageProfiles.map { profile ->
            if (profile.id == "en") profile.copy(inputMethod = InputMethodKind.RULES,
                rules = listOf(TextRule("x", ""), TextRule("xy", "✓"))) else profile
        })
        val bundle = (Compiler.compile(workspace) as CompileResult.Ok).bundle
        val editor = Editor()
        val session = KeyboardSession(bundle, "english", editor, FakePlatform())
        session.type("x")
        assertEquals("x", editor.host.composing)
        assertEquals(listOf("", "x"), session.engine.candidates)
        session.selectCandidate(0)
        assertEquals(listOf(""), editor.attempted)
        assertEquals("x", editor.host.composing)
        assertEquals(listOf("", "x"), session.engine.candidates)

        editor.refuse = false
        session.selectCandidate(0)
        assertEquals(listOf("", ""), editor.attempted)
        assertEquals("", editor.host.visible)
        assertEquals(emptyList<String>(), session.engine.candidates)
    }
}
