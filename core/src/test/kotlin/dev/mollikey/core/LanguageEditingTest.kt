package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.language.InputMethodEngine
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.EditorPort
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import dev.mollikey.core.validation.Validator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Visual editor, Language slice (D39): language, writing system, layout and input method are independent. The same
 * Latin group is interpreted differently by different language profiles; editing a profile never touches keys,
 * groups or layouts; text direction is not layout direction; runtime composition is never configuration.
 */
class LanguageEditingTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun LocalConfigurationService.ws() = draft().workspace!!
    private fun EditResult.ok(): EditResult.Applied = this as? EditResult.Applied ?: error("expected Applied, got $this")
    private fun LocalConfigurationService.session(kb: String, editor: EditorPort = FakeEditor()) = KeyboardSession(draft().bundle!!, kb, editor, FakePlatform())
    private fun shape(s: LocalConfigurationService, kb: String, group: String) = s.draft().bundle!!.keyboard(kb).groups.getValue(group)
        .let { g -> Triple(g.rows to g.columns, g.direction, g.keys.map { listOf(it.buttonId, it.row, it.column, it.rowSpan, it.columnSpan) }) }

    /**
     * The owner's chain: a new profile (writing system + input method) → a new keyboard on the existing Latin group →
     * it composes and offers candidates; the English keyboard, on the same group, types the same keys directly.
     */
    @Test fun theSameLatinGroupIsInterpretedByEachKeyboardsLanguage() {
        val s = svc()
        val p = s.createLanguageProfile("Chinese test", "zh-Hans").ok().createdId!!
        s.setWritingSystems(p, listOf("han")).ok()
        s.setInputMethod(p, InputMethodKind.PINYIN).ok()
        val kb = s.createKeyboard("Pinyin test", "latin", declareNeededStates = true).ok().createdId!!
        s.setLanguageProfile(kb, p).ok()
        assertEquals("the physical layout is the same", shape(s, "english", "latin"), shape(s, kb, "latin"))

        val composed = FakeEditor(); val c = s.session(kb, composed)
        c.type("nihao")
        assertEquals("nihao", c.engine.composing)
        assertTrue(c.engine.candidates.contains("你好"))
        c.selectCandidate(c.engine.candidates.indexOf("你好"))
        assertEquals("你好", composed.visible)

        val direct = FakeEditor(); s.session("english", direct).type("nihao")
        assertEquals("the same keys, typed directly", "nihao", direct.visible)
    }

    /** Negative control: changing the input method edits that profile only, never Buttons, Effects, Groups or Layouts. */
    @Test fun changingTheInputMethodRewritesNothingElse() {
        val s = svc()
        val before = s.ws()
        s.setInputMethod("en", InputMethodKind.ROMAJI_KANA).ok()
        s.setWritingSystems("en", listOf("arabic")).ok()
        val after = s.ws()
        assertEquals(before.buttons, after.buttons); assertEquals(before.effects, after.effects)
        assertEquals(before.groups, after.groups); assertEquals(before.layouts, after.layouts)
        assertEquals(before.keyboards, after.keyboards)
    }

    /** Negative control: choosing a profile for a keyboard is a reference change; no profile is edited. */
    @Test fun choosingAProfileNeverEditsProfiles() {
        val s = svc()
        val profiles = s.ws().languageProfiles
        s.setLanguageProfile("english", "zh-pinyin").ok()
        s.setLanguageProfile("english", "ja-romaji").ok()
        assertEquals(profiles, s.ws().languageProfiles)
    }

    /** Negative control: a shared profile edit reaches every keyboard using it. */
    @Test fun aSharedProfileEditReachesEveryKeyboard() {
        val s = svc()
        val users = s.languageUsages().getValue("en")
        assertTrue("en is shared: ${users.keyboardsDirect}", users.keyboardsDirect.containsAll(listOf("english", "communication")))
        s.setWritingSystems("en", listOf("arabic")).ok()
        for (kb in listOf("english", "communication")) assertEquals(kb, TextDirection.RTL, s.session(kb).textDirection)
    }

    /** Negative control: a detached copy is independent in both directions. */
    @Test fun aDetachedLanguageCopyIsIndependent() {
        val s = svc()
        val copy = s.detachLanguage("communication").ok().createdId!!
        s.setInputMethod("en", InputMethodKind.PINYIN).ok()
        assertEquals("the original's edits don't reach the copy", InputMethodKind.DIRECT, s.ws().languageProfiles.single { it.id == copy }.inputMethod)
        s.setWritingSystems(copy, listOf("arabic")).ok()
        assertEquals("the copy's edits don't reach the original", listOf("latin"), s.ws().languageProfiles.single { it.id == "en" }.writingSystemIds)
        assertEquals(copy, s.ws().keyboards.single { it.id == "communication" }.languageProfileId)
    }

    /** Negative control: text direction (writing system) is not layout direction, in either combination. */
    @Test fun textDirectionNeverBecomesLayoutDirection() {
        val s = svc()
        s.setWritingSystems("en", listOf("arabic")).ok()
        assertEquals("RTL text keeps an LTR layout", HorizontalDirection.LTR, shape(s, "english", "latin").second)
        s.setWritingSystems("ar", listOf("latin")).ok()
        assertEquals("LTR text keeps an RTL layout", HorizontalDirection.RTL, shape(s, "arabic", "arabic").second)
    }

    /** Negative control: the candidate bar follows text direction, never the layout's direction. */
    @Test fun candidateDirectionFollowsTextNotLayout() {
        val s = svc()
        s.setWritingSystems("ar", listOf("latin")).ok()
        val arabic = s.session("arabic")
        assertEquals(HorizontalDirection.RTL, arabic.activeGroup.direction)
        assertEquals(TextDirection.LTR, arabic.textDirection)
    }

    /** Negative control: composing never writes into the configuration (there is no path from a session to the draft). */
    @Test fun runtimeCompositionIsNeverPersisted() {
        val s = svc()
        val before = s.draftJson()
        val c = s.session("chinese-pinyin")
        c.type("nihao")
        assertTrue(c.engine.composing.isNotEmpty())
        assertEquals(before, s.draftJson())
        assertEquals(before, LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }.draftJson())
    }

    /** Negative control: a composing method that understands none of a keyboard's tokens is refused (VAL-027). */
    @Test fun anInputMethodThatUnderstandsNoneOfTheTokensIsRefused() {
        val s = svc()
        val p = s.createLanguageProfile("Korean on Latin", "ko").ok().createdId!!
        s.setInputMethod(p, InputMethodKind.HANGUL_2SET).ok()
        val r = s.setLanguageProfile("english", p)
        assertTrue("$r", r is EditResult.Rejected && r.report.errors.any { it.rule == "VAL-027" && "understands none" in it.message })
        assertTrue(InputMethodEngine.understands(InputMethodKind.HANGUL_2SET, "ㄱ"))
        assertFalse(InputMethodEngine.understands(InputMethodKind.HANGUL_2SET, "q"))
        assertTrue(InputMethodEngine.understands(InputMethodKind.PINYIN, "q"))
        assertTrue("the built-ins have no VAL-027 errors", Validator.validate(Templates.workspace()).errors.none { it.rule == "VAL-027" })
    }

    /** Negative control: a composition step whose commit is refused does not consume a one-shot state. */
    @Test fun aRefusedCompositionCommitKeepsTheOneShot() {
        class RefusingEditor(private val inner: FakeEditor = FakeEditor()) : EditorPort by inner { override fun commitText(text: String) = false }
        val s = KeyboardSession(Fixtures.bundle, "korean", RefusingEditor(), FakePlatform())
        s.type("ㄱㅏㄱ")
        assertEquals("각", s.engine.composing)
        s.tap("⇧")
        assertEquals("on", s.state.values["hangul-shift"])
        s.tap("ㅒ")                       // finishes 가 (commit refused) and starts 걔
        assertEquals("the refused commit did not consume Shift", "on", s.state.values["hangul-shift"])
    }

    // The highlight regression the owner asked to keep visible (composition changes, candidates identical) is
    // CandidateEffectsTest.newCompositionWithEqualCandidatesStillResetsTheHighlight.

    @Test fun refusalsExplainWhatIsWrong() {
        val s = svc()
        assertEquals(EditResult.Unavailable("'english' isn't a language tag (for example en, zh-Hans, ar, or x-yours for a language of your own)"), s.createLanguageProfile("x", "english"))
        assertEquals(EditResult.Unavailable("There is no writing system 'klingon'"), s.setWritingSystems("en", listOf("klingon")))
        assertEquals(EditResult.Unavailable("A writing system is listed twice"), s.setWritingSystems("en", listOf("latin", "latin")))
        assertEquals(EditResult.Unavailable("'Latin' isn't a script code (four letters, for example Latn or Arab)"), s.createWritingSystem("Latin 2", "Latin", TextDirection.LTR))
        val w = s.createWritingSystem("Hebrew", "Hebr", TextDirection.RTL).ok().createdId!!
        assertEquals(TextDirection.RTL, s.ws().writingSystems.single { it.id == w }.textDirection)
    }
}
