package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.language.RuleInput
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import dev.mollikey.core.validation.Validator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * D53: a language whose input method is its own rules. Nothing in the code knows the script: an invented one works
 * the same as a real one, and the rules travel with the language as data.
 */
class RuleLanguageTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun EditResult.ok(): EditResult.Applied = this as? EditResult.Applied ?: error("expected Applied, got $this")
    private val invented = listOf(TextRule("a", "Ⲁ"), TextRule("s", "Ϣ"), TextRule("sh", "ϣ"), TextRule("shh", "Ⳁ"), TextRule("k", "Ⲕ"))

    @Test fun longestRuleWinsAndWaitingLettersShowAsTyped() {
        val e = RuleInput(invented)
        e.token("s"); assertEquals("s could still become sh: shown as typed", "s", e.composing)
        e.token("h"); assertEquals("sh could still become shh", "sh", e.composing)
        e.token("a"); assertEquals("ϣⲀ", e.composing)
        e.token("x"); assertEquals("a letter no rule mentions is typed as it is", "ϣⲀx", e.composing)
        assertEquals("ϣⲀx", e.finish()); assertEquals("", e.composing)
    }

    @Test fun finishingConvertsWaitingLettersAndBackspaceUndoesOneTypedLetter() {
        val e = RuleInput(invented)
        e.token("k"); e.token("s")
        assertEquals("Ⲕs", e.composing)
        assertEquals(listOf("ⲔϢ", "ks"), e.candidates)
        assertTrue(e.backspace()); assertEquals("Ⲕ", e.composing)
        assertTrue(e.backspace()); assertFalse("nothing left to undo", e.backspace())
    }

    @Test fun rulesAreReadFromTextAndWrittenBack() {
        val (rules, bad) = RuleInput.parse("# my script\nsh = ϣ\n\na=Ⲁ\n= nothing\neq = a=b\n")
        assertEquals(listOf(TextRule("sh", "ϣ"), TextRule("a", "Ⲁ"), TextRule("eq", "a=b")), rules)
        assertEquals(listOf(5), bad)
        assertEquals(rules, RuleInput.parse(RuleInput.format(rules)).first)
    }

    /** The owner's chain: a new language with rules → a keyboard on the existing Latin group → it writes the script. */
    @Test fun aRulesLanguageWritesItsScriptFromTheLatinGroup() {
        val s = svc()
        val p = s.createLanguageProfile("Invented", "x-invented").ok().createdId!!
        s.setInputMethod(p, InputMethodKind.RULES).ok()
        assertTrue("no rules yet: a warning, not a block", Validator.validate(s.draft().workspace!!).issues.any { it.rule == "VAL-030" && it.severity.name == "WARNING" })
        s.setLanguageRules(p, invented).ok()
        val kb = s.createKeyboard("Invented keys", "latin", declareNeededStates = true).ok().createdId!!
        s.setLanguageProfile(kb, p).ok()

        val ed = FakeEditor(); val c = KeyboardSession(s.draft().bundle!!, kb, ed, FakePlatform())
        c.type("sha")
        assertEquals("ϣⲀ", c.engine.composing)
        c.selectCandidate(0)
        assertEquals("ϣⲀ", ed.visible)
        assertTrue("valid", Validator.validate(s.draft().workspace!!).issues.none { it.rule == "VAL-030" })
    }

    @Test fun conflictingRulesAreRefusedNotGuessed() {
        val s = svc()
        val p = s.createLanguageProfile("Invented", "x-invented").ok().createdId!!
        val r = s.setLanguageRules(p, listOf(TextRule("a", "1"), TextRule("a", "2")))
        assertTrue(r !is EditResult.Applied)
        assertTrue(s.setLanguageRules(p, listOf(TextRule("", "1"))) !is EditResult.Applied)
    }

    @Test fun aRuleWithAnEmptyDisplayStillHasAnUnfinishedWordForSend() {
        val config = svc()
        val profile = config.createLanguageProfile("Invented", "x-invented").ok().createdId!!
        config.setInputMethod(profile, InputMethodKind.RULES).ok()
        config.setLanguageRules(profile, listOf(TextRule("x", ""))).ok()
        val keyboard = config.createKeyboard("Invented keys", "latin", declareNeededStates = true).ok().createdId!!
        config.setLanguageProfile(keyboard, profile).ok()
        config.setInteractionBinding("enter", Trigger.LONG_PRESS, Effect.EditorAction("", EditorActionKind.SEND)).ok()
        val editor = FakeEditor(hasAction = true)
        val platform = FakePlatform()
        val session = KeyboardSession(config.draft().bundle!!, keyboard, editor, platform)
        session.type("x")
        assertEquals("", session.engine.composing)
        assertEquals(listOf("", "x"), session.engine.candidates)
        session.tap("Enter", Trigger.LONG_PRESS)
        assertEquals(listOf("Finish the current word before sending"), platform.notices)
        assertEquals(listOf("", "x"), session.engine.candidates)
        assertTrue(editor.actions.isEmpty())
        session.selectCandidate(1)
        assertEquals("x", editor.visible)
        session.tap("Enter", Trigger.LONG_PRESS)
        assertEquals(listOf(EditorActionKind.SEND), editor.actions)
    }
}
