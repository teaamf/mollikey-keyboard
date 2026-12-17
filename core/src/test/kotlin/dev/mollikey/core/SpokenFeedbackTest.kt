package dev.mollikey.core

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.model.*
import dev.mollikey.core.validation.Validator
import org.junit.Assert.*
import org.junit.Test

/** FEATURES §31: what spoken feedback says is configuration (DESCRIPTION, LABEL or CUSTOM_TEXT), cascading per field. */
class SpokenFeedbackTest {
    private val m = Fixtures.minimal()

    private fun ws(kb: FeedbackProfile, delOverride: FeedbackProfile? = null) = m.copy(
        feedbackProfiles = listOf(kb.copy(id = "kb")),
        keyboards = listOf(m.keyboards[0].copy(feedbackProfileId = "kb")),
        buttons = m.buttons.map { if (it.id == "del" && delOverride != null) it.copy(feedbackOverride = delOverride) else it },
    )

    private fun spoken(ws: Workspace, button: String): String? {
        val key = (Compiler.compile(ws) as CompileResult.Ok).bundle.keyboards[0].groups.getValue("g").keys.first { it.buttonId == button }
        return key.feedback.spokenText(key.base.presentation)
    }

    @Test fun defaultSpeaksTheDescriptionThenTheLabelAsBefore() {
        val w = ws(FeedbackProfile(speak = true))
        assertEquals("Delete", spoken(w, "del"))
        assertEquals("a", spoken(w, "a"))  // no description: the label
    }

    @Test fun labelSourceSpeaksWhatTheKeyShows() {
        assertEquals("⌫", spoken(ws(FeedbackProfile(speak = true, spokenSource = SpokenFeedbackSource.LABEL)), "del"))
    }

    @Test fun customTextIsSpokenForThatKeyOnly() {
        val w = ws(FeedbackProfile(speak = true), delOverride = FeedbackProfile(spokenSource = SpokenFeedbackSource.CUSTOM_TEXT, speakText = "Rub out"))
        assertEquals("Rub out", spoken(w, "del"))
        assertEquals("a", spoken(w, "a"))
    }

    @Test fun nothingIsSpokenWhenSpeechIsOff() {
        assertNull(spoken(ws(FeedbackProfile(speak = false, spokenSource = SpokenFeedbackSource.LABEL)), "a"))
    }

    @Test fun customTextWithoutTextIsRejectedWhereItApplies() {
        val bad = ws(FeedbackProfile(speak = true, spokenSource = SpokenFeedbackSource.CUSTOM_TEXT))
        val issues = Validator.validate(bad).issues.filter { it.rule == "VAL-023" }
        assertEquals(m.buttons.size, issues.size)
        assertTrue(Compiler.compile(bad) is CompileResult.Rejected)
        // Speech off: the setting has no effect, so it is not an error.
        assertTrue(Validator.validate(ws(FeedbackProfile(speak = false, spokenSource = SpokenFeedbackSource.CUSTOM_TEXT))).issues.none { it.rule == "VAL-023" })
    }

    @Test fun builtInsKeepTheirSpokenFeedback() {
        val aac = Fixtures.bundle.keyboard("communication").groups.getValue("aac-board").keys
        val spokenAac = aac.mapNotNull { it.feedback.spokenText(it.base.presentation) }
        assertTrue(spokenAac.isNotEmpty())
        aac.forEach { k -> if (k.feedback.speak) assertEquals(k.base.presentation.contentDescription ?: k.base.presentation.text, k.feedback.spokenText(k.base.presentation)) }
    }
}
