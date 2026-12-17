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

/** Visual editor slice 4: presentation, style and feedback of a Button, as separate concerns edited by commands. */
class ButtonEditingTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun LocalConfigurationService.ws() = draft().workspace!!
    private fun LocalConfigurationService.button(id: String) = ws().buttons.single { it.id == id }
    private fun LocalConfigurationService.compiledKey(keyboard: String, group: String, id: String) =
        draft().bundle!!.keyboard(keyboard).groups.getValue(group).keys.first { it.buttonId == id }
    private fun EditResult.ok(): EditResult.Applied = this as? EditResult.Applied ?: error("expected Applied, got $this")

    /** The owner's sequence: text → icon → image, with descriptions where there is no visible text. */
    @Test fun presentationIsOneCompositionalObjectAndNeverTouchesWhatTheKeyDoes() {
        val s = svc()
        val id = s.createButton("Hi").ok().createdId!!
        s.setInteractionBinding(id, Trigger.TAP, Effect.CommitText("", "hi")).ok()
        val bindings = s.button(id).bindings
        assertEquals("Hi", s.button(id).presentation.spokenLabel)
        s.setButtonPresentation(id, "", "img-help", "", "Ask for help").ok()                // icon only, described
        assertEquals(Presentation(iconAssetId = "img-help", contentDescription = "Ask for help"), s.button(id).presentation)
        s.setButtonPresentation(id, "Water", "", "img-water", "").ok()                      // image + visible text
        assertEquals("Water", s.button(id).presentation.spokenLabel)
        assertEquals("presentation edits never change what the key does", bindings, s.button(id).bindings)
    }

    @Test fun keysWithoutVisibleTextNeedADescriptionAndIconPlusImageIsRefused() {
        val s = svc()
        val before = s.draftJson()
        val r = s.setButtonPresentation("key-q", "", "img-help", "", "")
        assertTrue(r is EditResult.Rejected && r.report.errors.any { it.rule == "VAL-015" })
        val both = s.setButtonPresentation("key-q", "q", "img-help", "img-water", "")
        assertTrue(both is EditResult.Rejected && both.report.errors.any { it.rule == "VAL-024" })
        assertEquals("nothing saved", before, s.draftJson())
    }

    /** A Button is shared: one edit changes every placement of it, in every keyboard. */
    @Test fun editingASharedButtonChangesEveryPlacement() {
        val s = svc()
        s.setButtonPresentation("key-q", "Q!", "", "", "").ok()
        for (kb in listOf("english", "chinese-pinyin", "japanese-romaji"))
            assertEquals(kb, "Q!", s.compiledKey(kb, "latin", "key-q").base.presentation.text)
    }

    /** A sparse override sets only what it names; the profile is referenced, never cloned or edited. */
    @Test fun styleIsAProfileReferencePlusASparseOverride() {
        val s = svc()
        val profiles = s.ws().styleProfiles
        s.setButtonStyleProfile("key-q", "accent-key").ok()
        s.setButtonStyleOverride("key-q", StyleProperties(background = "#FF8B0000")).ok()
        assertEquals("no profile cloned or changed", profiles, s.ws().styleProfiles)
        assertEquals(StyleProperties(background = "#FF8B0000"), s.button("key-q").styleOverride)
        val st = s.compiledKey("english", "latin", "key-q").base.style
        assertEquals("#FF8B0000", st.background)
        assertEquals("the profile still supplies the rest", "#FFFFFFFF", st.foreground)
        val why = s.explain("english", "latin", "key-q")
        assertEquals("button 'key-q' override", why["style.background"])
        assertEquals("button 'key-q' profile 'accent-key'", why["style.foreground"])
        s.removeButtonStyleOverride("key-q").ok(); s.setButtonStyleProfile("key-q", null).ok()
        assertEquals("back to exactly the inherited configuration", Templates.workspace(), s.ws())
    }

    /** Feedback is inherited; a per-key override is sparse and never edits the keyboard's profile. */
    @Test fun feedbackOverridesAreSparseAndPerKey() {
        val s = svc()
        val profiles = s.ws().feedbackProfiles
        // D62: the built-in "Standard" profile sets nothing of its own, so haptics come from the defaults (or the app's).
        assertEquals("default", s.explain("english", "latin", "key-q")["feedback.haptic"])
        s.setButtonFeedbackOverride("key-q", FeedbackProfile(speak = true)).ok()
        assertEquals(profiles, s.ws().feedbackProfiles)
        val q = s.compiledKey("english", "latin", "key-q").feedback
        assertTrue(q.speak); assertTrue("haptic still inherited", q.haptic)
        assertFalse("other keys unchanged", s.compiledKey("english", "latin", "key-w").feedback.speak)
        s.removeButtonFeedbackOverride("key-q").ok()
        assertEquals(Templates.workspace(), s.ws())
    }

    /** State styling applies only in its state: the Shift highlight is not the key's normal look. */
    @Test fun stateStylingAppliesOnlyWhenItsStateMatches() {
        val s = svc()
        val shift = s.draft().bundle!!.keyboard("english").groups.getValue("latin").keys.first { k -> k.variants.any { it.style != null } }
        val variant = shift.variants.first { it.style != null }
        val normal = shift.face(emptyMap()).style
        val inState = shift.face(mapOf(variant.condition.stateId to variant.condition.value)).style
        assertNotEquals(normal.background, inState.background)
        assertEquals(normal, shift.face(mapOf(variant.condition.stateId to "something-else")).style)
    }
}
