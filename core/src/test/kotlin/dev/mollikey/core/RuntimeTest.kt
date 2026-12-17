package dev.mollikey.core

import dev.mollikey.core.model.EditorActionKind
import dev.mollikey.core.model.Trigger
import org.junit.Assert.*
import org.junit.Test

/** Behavior through the built-in keyboards, observed only through the fake editor/platform. */
class RuntimeTest {
    @Test fun englishTypingShiftOneShotAndDelete() {
        val ed = FakeEditor(); val s = Fixtures.session("english", ed)
        s.type("hi"); s.tap("space")
        s.tap("⇧"); s.tap("T"); s.type("here")
        assertEquals("hi There", ed.visible)
        s.tap("⌫"); s.tap("⌫")
        assertEquals("hi The", ed.visible)
    }

    @Test fun capsLockPersistsUntilTurnedOff() {
        val ed = FakeEditor(); val s = Fixtures.session("english", ed)
        s.type("a")
        s.tap("⇧"); s.type("Bc")
        s.tap("⇧", Trigger.LONG_PRESS)
        s.type("DE")
        s.tap("Caps lock, on")
        s.type("f")
        assertEquals("aBcDEf", ed.visible)
    }

    @Test fun lockingFromTemporaryUppercaseThenUnlockingBeforeTypingRestoresLowercase() {
        val ed = FakeEditor(); val s = Fixtures.session("english", ed)
        s.tap("⇧")
        s.tap("⇧", Trigger.LONG_PRESS)
        s.tap("Caps lock, on")
        s.type("a")
        assertEquals("a", ed.visible)
    }

    @Test fun frenchVariantAddsAccentPopupWithoutCopyingTheGroup() {
        val ed = FakeEditor(); val s = Fixtures.session("french", ed)
        s.tap("e", Trigger.LONG_PRESS)
        assertEquals("fr-e-popup", s.state.popupGroupId)
        s.tap("é")
        assertNull(s.state.popupGroupId)
        s.type("t")
        assertEquals("ét", ed.visible)
        // English uses the same base group, where long-press does nothing.
        val en = Fixtures.session("english")
        val eKey = en.activeGroup.keys.first { en.face(it).presentation.text == "e" }
        assertFalse(en.trigger(eKey, Trigger.LONG_PRESS))
    }

    @Test fun sharedSymbolsGroupNavigatesHomePerKeyboard() {
        val ko = Fixtures.session("korean")
        ko.tap("?123"); assertEquals("symbols", ko.state.groupId)
        ko.tap("ABC"); assertEquals("hangul", ko.state.groupId)
        val en = Fixtures.session("english")
        en.tap("?123"); en.tap("ABC"); assertEquals("latin", en.state.groupId)
    }

    @Test fun pinyinComposesAndSpaceConfirms() {
        val ed = FakeEditor(); val s = Fixtures.session("chinese-pinyin", ed)
        s.type("nihao")
        assertEquals("nihao", ed.composing)
        assertEquals("你好", s.engine.candidates.first())
        s.tap("space")
        assertEquals("你好", ed.visible)
        s.type("wo"); s.selectCandidate(0)
        assertEquals("你好我", ed.visible)
    }

    /**
     * A password field gets the letters as typed: no composition, no candidates made from the password, in every
     * converting input method (Android's IME guidance: keep password text out of the suggestion bar).
     */
    @Test fun passwordFieldsTypeLettersDirectlyEvenOnConvertingKeyboards() {
        for (kb in listOf("chinese-pinyin", "japanese-romaji", "korean")) {
            val ed = FakeEditor(isSensitive = true); val s = Fixtures.session(kb, ed)
            s.type(if (kb == "korean") "ㅎ" else "nihao")
            assertEquals("$kb: nothing composing", "", ed.composing)
            assertTrue("$kb: no candidates from the password", s.engine.candidates.isEmpty())
            assertEquals("$kb: typed as is", if (kb == "korean") "ㅎ" else "nihao", ed.committed.toString())
        }
    }

    /** The same field becoming a password field (input restarted, not a new field) drops the composition and types directly. */
    @Test fun aFieldThatBecomesSensitiveSwitchesToDirectTyping() {
        val ed = FakeEditor()
        var sensitive = false
        val port = object : dev.mollikey.core.runtime.EditorPort by ed { override val isSensitive get() = sensitive }
        val s = dev.mollikey.core.runtime.KeyboardSession(Fixtures.bundle, "chinese-pinyin", port, FakePlatform())
        s.type("ni"); assertEquals("ni", ed.composing)
        sensitive = true; s.fieldRestarted()
        assertTrue(s.engine.candidates.isEmpty())
        s.type("hao"); assertEquals("", ed.composing)
        sensitive = false; s.fieldRestarted()
        s.type("ni"); assertEquals("back to Pinyin", "ni", ed.composing)
    }

    @Test fun pinyinPartialSelectionKeepsRemainingSyllables() {
        val ed = FakeEditor(); val s = Fixtures.session("chinese-pinyin", ed)
        s.type("nihaoma")
        val idx = s.engine.candidates.indexOf("你好")
        assertTrue(idx >= 0)
        s.selectCandidate(idx)
        assertEquals("你好", ed.committed.toString())
        assertEquals("ma", ed.composing)
        s.tap("⌫"); s.tap("⌫")
        assertEquals("你好", ed.visible)
        s.tap("⌫"); assertEquals("你", ed.visible)
    }

    @Test fun sameLatinGroupServesThreeInputMethods() {
        val en = Fixtures.bundle.keyboard("english"); val zh = Fixtures.bundle.keyboard("chinese-pinyin"); val ja = Fixtures.bundle.keyboard("japanese-romaji")
        assertEquals(en.groups["latin"], zh.groups["latin"]); assertEquals(en.groups["latin"], ja.groups["latin"])
        assertEquals(1, Fixtures.builtIn.groups.count { it.id == "latin" })
    }

    @Test fun romajiToKana() {
        val ed = FakeEditor(); val s = Fixtures.session("japanese-romaji", ed)
        s.type("konnnichiha"); s.tap("space")
        assertEquals("こんにちは", ed.visible)
        s.type("kitte"); s.tap("space")
        assertEquals("こんにちはきって", ed.visible)
    }

    @Test fun hangulComposition() {
        val ed = FakeEditor(); val s = Fixtures.session("korean", ed)
        s.type("ㅎㅏㄴㄱㅡㄹ")
        assertEquals("한글", ed.visible)
        s.tap("⌫")
        assertEquals("한그", ed.visible)
    }

    @Test fun graphemeAwareDelete() {
        val ed = FakeEditor(); val s = Fixtures.session("english", ed)
        s.tap("☺"); s.tap("👩‍💻"); s.tap("👍🏽"); s.tap("🇵🇹")
        s.tap("⌫"); assertEquals("👩‍💻👍🏽", ed.visible)
        s.tap("⌫"); assertEquals("👩‍💻", ed.visible)
        s.tap("⌫"); assertEquals("", ed.visible)
    }

    @Test fun enterUsesFieldActionOrNewline() {
        val single = FakeEditor(hasAction = true); Fixtures.session("english", single).tap("Enter")
        assertEquals(listOf(EditorActionKind.ENTER), single.actions); assertEquals("", single.visible)
        val multi = FakeEditor(isMultiLine = true, hasAction = false); Fixtures.session("english", multi).tap("Enter")
        assertEquals("\n", multi.visible)
    }

    @Test fun enterWhileComposingCommitsCompositionOnly() {
        val ed = FakeEditor(hasAction = true); val s = Fixtures.session("chinese-pinyin", ed)
        s.type("ni"); s.tap("Enter")
        assertEquals("ni", ed.visible); assertTrue(ed.actions.isEmpty())
    }

    @Test fun explicitSendWaitsForTheUserToFinishComposition() {
        val source = dev.mollikey.core.edit.Editing.setInteractionBinding(
            Fixtures.builtIn, "enter", Trigger.LONG_PRESS, dev.mollikey.core.model.Effect.EditorAction("", EditorActionKind.SEND)
        )
        val bundle = (dev.mollikey.core.compile.Compiler.compile(source) as dev.mollikey.core.compile.CompileResult.Ok).bundle
        val editor = FakeEditor(hasAction = true)
        val platform = FakePlatform()
        val session = dev.mollikey.core.runtime.KeyboardSession(bundle, "chinese-pinyin", editor, platform)

        session.type("ni")
        val candidates = session.engine.candidates.toList()
        val chosen = candidates.first()
        session.tap("Enter", Trigger.LONG_PRESS)
        session.tap("Enter", Trigger.LONG_PRESS)
        assertTrue(editor.actions.isEmpty())
        assertEquals("", editor.committed.toString())
        assertEquals("ni", editor.composing)
        assertEquals("ni", session.engine.composing)
        assertEquals(candidates, session.engine.candidates)
        assertEquals(List(2) { "Finish the current word before sending" }, platform.notices)

        session.selectCandidate(0)
        assertEquals(chosen, editor.committed.toString())
        session.tap("Enter", Trigger.LONG_PRESS)
        assertEquals(listOf(EditorActionKind.SEND), editor.actions)
        assertEquals(chosen, editor.visible)
    }

    @Test fun aacPayloadSpeaksAndTypes() {
        val ed = FakeEditor(); val pf = FakePlatform(); val s = Fixtures.session("communication", ed, pf)
        s.tap("Water")
        assertEquals(listOf("I would like some water"), pf.spoken)
        assertEquals("I would like some water", ed.visible)
    }

    /** D64: speech is in the keyboard's language (its voice when the phone has one), not the phone's. */
    @Test fun speechAndSpokenFeedbackCarryTheKeyboardsLanguage() {
        val pf = FakePlatform(); val s = Fixtures.session("communication", FakeEditor(), pf)
        s.tap("Water")
        assertEquals(listOf<String?>("en"), pf.spokenLanguages)
        val cue = s.pressFeedback(s.activeGroup.keys.first { s.face(it).presentation.text == "Water" })
        assertEquals("en", cue?.languageTag)
        val zh = Fixtures.session("chinese-pinyin", FakeEditor(), FakePlatform())
        assertEquals("zh-Hans", zh.pressFeedback(zh.activeGroup.keys.first())?.languageTag)
    }

    /** D67, D77: capitals where a sentence starts — on unless turned off, only where the field asks; never in passwords. */
    @Test fun autoCapitalisationFollowsTheSettingTheFieldAndThePerson() {
        val on = (dev.mollikey.core.compile.Compiler.compile(Fixtures.builtIn.copy(app = dev.mollikey.core.model.AppSettings(autoCapitalize = true))) as dev.mollikey.core.compile.CompileResult.Ok).bundle
        fun session(b: dev.mollikey.core.compile.CompiledBundle, ed: FakeEditor) = dev.mollikey.core.runtime.KeyboardSession(b, "english", ed, FakePlatform()).also { it.resetForNewField() }
        // A letter key shows its capital at a sentence start: tap whichever face is shown.
        fun dev.mollikey.core.runtime.KeyboardSession.type(text: String) = text.forEach { c -> runCatching { tap(c.toString()) }.getOrElse { tap(c.uppercase()) } }
        val byDefault = FakeEditor().apply { sentenceCaps = true }
        session(Fixtures.bundle, byDefault).type("hi")
        assertEquals("on by default (D77)", "Hi", byDefault.visible)
        val offBundle = (dev.mollikey.core.compile.Compiler.compile(Fixtures.builtIn.copy(app = dev.mollikey.core.model.AppSettings(autoCapitalize = false))) as dev.mollikey.core.compile.CompileResult.Ok).bundle
        val off = FakeEditor().apply { sentenceCaps = true }
        session(offBundle, off).type("hi")
        assertEquals("turned off", "hi", off.visible)

        val ed = FakeEditor().apply { sentenceCaps = true }; val s = session(on, ed)
        s.type("hi"); s.tap("."); s.tap("space"); s.type("ok")
        assertEquals("Hi. Ok", ed.visible)
        s.tap("."); s.tap("space"); s.tap("⇧"); s.type("no")
        assertEquals("the person's Shift wins", "Hi. Ok. no", ed.visible)
        s.tap("⌫"); s.tap("⌫"); s.type("ya")
        assertEquals("deleting back to a sentence start capitalises again", "Hi. Ok. Ya", ed.visible)
        s.tap("⌫"); s.tap("⌫"); s.tap("⌫"); s.type("z")
        assertEquals("no longer at a sentence start: no capital", "Hi. Ok.z", ed.visible)

        val plain = FakeEditor(); session(on, plain).type("hi")
        assertEquals("a field that doesn't ask", "hi", plain.visible)
        val pw = FakeEditor(isSensitive = true).apply { sentenceCaps = true }; session(on, pw).type("hi")
        assertEquals("never in a password field", "hi", pw.visible)
    }

    @Test fun speechFailureNeverFallsBackToExtraTyping() {
        val ed = FakeEditor(); val pf = FakePlatform(speechOk = false); val s = Fixtures.session("communication", ed, pf)
        s.tap("Help")
        assertEquals("Please help me", ed.visible) // typed once, by policy — not a second time as a fallback
        assertTrue(pf.notices.single().contains("speech"))
    }

    @Test fun sensitiveFieldsNeverSpeak() {
        val ed = FakeEditor(isSensitive = true); val pf = FakePlatform(); val s = Fixtures.session("communication", ed, pf)
        s.tap("Yes")
        assertTrue(pf.spoken.isEmpty())
    }

    @Test fun emergencyGroupAndAudioAsset() {
        val ed = FakeEditor(); val pf = FakePlatform(); val s = Fixtures.session("communication", ed, pf)
        s.tap("🔔 Chime"); assertEquals(listOf("audio-chime"), pf.played)
        s.tap("Emergency"); s.tap("I need help now")
        assertEquals("I need help now", ed.visible)
        s.tap("Back"); assertEquals("aac-board", s.state.groupId)
    }

    @Test fun arabicLayoutIsRightToLeftAndCommitsLogicalText() {
        val ed = FakeEditor(); val s = Fixtures.session("arabic", ed)
        assertEquals(dev.mollikey.core.model.HorizontalDirection.RTL, s.activeGroup.direction)
        assertEquals(dev.mollikey.core.model.TextDirection.RTL, s.textDirection)
        s.type("سلام")
        assertEquals("سلام", ed.visible)
    }

    @Test fun directTypingNeverTouchesTheComposingRegion() {
        val ed = FakeEditor(); val s = Fixtures.session("english", ed)
        s.type("hello"); s.tap("⌫")
        assertEquals("hell", ed.visible); assertEquals(0, ed.composingCalls)
    }

    @Test fun abandonedCompositionIsDropped() {
        val ed = FakeEditor(); val s = Fixtures.session("chinese-pinyin", ed)
        s.type("ni"); s.abandonComposition()
        assertEquals("", s.engine.composing); s.type("wo"); assertEquals("wo", ed.composing)
    }

    @Test fun newFieldResetsRuntimeState() {
        val s = Fixtures.session("english"); s.tap("⇧"); s.tap("?123")
        s.resetForNewField()
        assertEquals("latin", s.state.groupId); assertEquals("lower", s.state.values["case"])
    }

    @Test fun setKeyboardSwitchesKeyboardFlushesCompositionAndResetsState() {
        val ed = FakeEditor()
        val pf = FakePlatform()
        val s = Fixtures.session("english", ed, pf)
        s.tap("?123")
        assertTrue(s.runTool(dev.mollikey.core.model.Effect.SetKeyboard("", "chinese-pinyin")))
        assertEquals("chinese-pinyin", s.keyboard.id)
        assertEquals(listOf("chinese-pinyin"), pf.switchedKeyboards)
        assertEquals("latin", s.state.groupId)

        s.type("ni")
        assertEquals("ni", ed.composing)
        assertTrue(s.runTool(dev.mollikey.core.model.Effect.SetKeyboard("", "english")))
        assertEquals("english", s.keyboard.id)
        assertEquals("ni", ed.committed.toString())
        assertEquals("", ed.composing)
        assertEquals("latin", s.state.groupId)
        assertEquals("lower", s.state.values["case"])

        // Switching to a keyboard in a field asking for sentence capitals runs behaviours for the new keyboard.
        val capsEd = FakeEditor().apply { sentenceCaps = true }
        val capsSession = Fixtures.session("french", capsEd, pf)
        assertTrue(capsSession.runTool(dev.mollikey.core.model.Effect.SetKeyboard("", "english")))
        assertEquals("upper", capsSession.state.values["case"])

        // If the editor refuses commit during composition flush, or platform refuses the switch, stay on the current keyboard.
        val refusingEditor = object : dev.mollikey.core.runtime.EditorPort by FakeEditor() {
            override fun commitText(text: String) = false
        }
        val refusingSession = dev.mollikey.core.runtime.KeyboardSession(Fixtures.bundle, "chinese-pinyin", refusingEditor, pf)
        refusingSession.type("wo")
        assertFalse(refusingSession.runTool(dev.mollikey.core.model.Effect.SetKeyboard("", "english")))
        assertEquals("chinese-pinyin", refusingSession.keyboard.id)
        assertEquals("wo", refusingSession.engine.composing)

        pf.switchKeyboardOk = false
        assertFalse(s.runTool(dev.mollikey.core.model.Effect.SetKeyboard("", "french")))
        assertEquals("english", s.keyboard.id)
    }

    @Test fun enterKeySpokenLabelFollowsEditorActionAndFallsBackInMultiline() {
        var label: String? = "Search"
        val ed = object : dev.mollikey.core.runtime.EditorPort by FakeEditor() {
            override val enterActionLabel: String? get() = label
        }
        val s = dev.mollikey.core.runtime.KeyboardSession(Fixtures.bundle, "english", ed, FakePlatform())
        val enterKey = s.activeGroup.keys.single { k ->
            val fx = s.face(k).bindings[dev.mollikey.core.model.Trigger.TAP]?.let { s.bundle.effects[it] }
            fx is dev.mollikey.core.model.Effect.EditorAction && fx.action == dev.mollikey.core.model.EditorActionKind.ENTER
        }
        assertEquals("Search", s.spokenLabel(enterKey))

        label = null
        assertEquals("Enter", s.spokenLabel(enterKey))
    }

    @Test fun reconcileBehavioursCorrectsStaleAsyncCapitalisationWithoutDoubleCounting() {
        var hostCaps = true
        val ed = object : dev.mollikey.core.runtime.EditorPort by FakeEditor() {
            override val wantsSentenceCaps = true
            override fun sentenceCapsAtCursor() = hostCaps
        }
        val s = dev.mollikey.core.runtime.KeyboardSession(Fixtures.bundle, "english", ed, FakePlatform())
            .also { it.resetForNewField() }
        assertEquals("upper", s.state.values["case"])
        assertEquals(1, s.behaviourCounts()["sentence-capitals"]?.acted)

        // Identical host state must not double-count.
        s.reconcileBehaviours()
        assertEquals("upper", s.state.values["case"])
        assertEquals(1, s.behaviourCounts()["sentence-capitals"]?.acted)

        // When async host selection settles mid-word (hostCaps=false), automatic shift drops to lower.
        hostCaps = false
        s.reconcileBehaviours()
        assertEquals("lower", s.state.values["case"])
    }

    @Test fun doubleSpacePeriodInsertsPeriodOnlyWhenOptedIn() {
        // Default off: double space stays two spaces.
        val edOff = FakeEditor()
        val sOff = Fixtures.session("english", edOff)
        sOff.type("hi"); sOff.tap("space"); sOff.tap("space"); sOff.type("there")
        assertEquals("hi  there", edOff.visible)

        // Opt-in on: double space after a word becomes ". " (and respects 3rd space + sensitive fields).
        val ws = dev.mollikey.core.edit.AppSettingsEditing.setAppDoubleSpacePeriod(dev.mollikey.core.templates.Templates.workspace(), true)
        val compiled = (dev.mollikey.core.compile.Compiler.compile(ws) as dev.mollikey.core.compile.CompileResult.Ok).bundle
        val baseOn = FakeEditor()
        val edOn = object : dev.mollikey.core.runtime.EditorPort by baseOn {
            override val wantsSentenceCaps = true
        }
        val sOn = dev.mollikey.core.runtime.KeyboardSession(compiled, "english", edOn, FakePlatform())
            .also { it.resetForNewField() }
        sOn.tap("H"); sOn.tap("i"); sOn.tap("space"); sOn.tap("space")
        assertEquals("Hi. ", baseOn.visible)
        sOn.tap("space")
        assertEquals("Hi.  ", baseOn.visible)
        assertEquals("upper", sOn.state.values["case"])

        val baseSensitive = FakeEditor()
        val sensitiveEd = object : dev.mollikey.core.runtime.EditorPort by baseSensitive {
            override val isSensitive = true
        }
        val sSensitive = dev.mollikey.core.runtime.KeyboardSession(compiled, "english", sensitiveEd, FakePlatform())
            .also { it.resetForNewField() }
        sSensitive.type("pw"); sSensitive.tap("space"); sSensitive.tap("space")
        assertEquals("pw  ", baseSensitive.visible)
    }
}
