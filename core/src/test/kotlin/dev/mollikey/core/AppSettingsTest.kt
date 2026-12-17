package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.ExportResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.model.*
import dev.mollikey.core.resolve.KeyHeightResolver
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * D62 (owner, 15 October): settings set once for the whole app, overridable by a keyboard, group or key; row height
 * close to Gboard's by default. The app is the one place height is normally set (owner, 28 June: not in two places).
 */
class AppSettingsTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun EditResult.ok(): EditResult.Applied = this as? EditResult.Applied ?: error("expected Applied, got $this")
    private fun LocalConfigurationService.compiled(): dev.mollikey.core.compile.CompiledBundle {
        assertTrue(activate() is ActivateResult.Activated); return active().bundle
    }
    private fun LocalConfigurationService.height(keyboard: String, group: String) = compiled().keyboard(keyboard).groups.getValue(group).rowHeightDp

    @Test fun rowsDefaultToAFamiliarHeightAndPictureKeysToATallerOne() {
        val s = svc()
        assertEquals(KeyHeightResolver.DEFAULT_DP, s.height("english", "latin"))
        assertEquals(44f, KeyHeightResolver.DEFAULT_DP)
        assertEquals(KeyHeightResolver.PICTURES_DP, s.height("communication", "aac-board"))
    }

    @Test fun theAppsHeightReachesEveryKeyboardAndAKeyboardOrGroupCanOverrideIt() {
        val s = svc()
        s.setAppKeyHeight(40f).ok()
        assertEquals(40f, s.height("english", "latin"))
        assertEquals(40f, s.height("korean", "hangul"))
        assertEquals("pictures keep their own default", KeyHeightResolver.PICTURES_DP, s.height("communication", "aac-board"))

        s.setKeyboardKeyHeight("korean", 50f).ok()
        assertEquals(50f, s.height("korean", "hangul"))
        assertEquals("other keyboards still follow the app", 40f, s.height("english", "latin"))

        s.setGroupKeyHeight("symbols", 36f).ok()
        assertEquals(36f, s.height("english", "symbols"))
        assertEquals(36f, s.height("korean", "symbols"))
        s.setGroupKeyHeight("aac-board", 120f).ok()
        assertEquals("a picture group's own setting counts", 120f, s.height("communication", "aac-board"))

        val why = s.explain("korean", "symbols", s.draft().workspace!!.groups.single { it.id == "symbols" }.placements.first().buttonId)
        assertEquals("group 'symbols'", why["layout.keyHeightDp"])
        s.setGroupKeyHeight("symbols", null).ok()
        s.setKeyboardKeyHeight("korean", null).ok()
        assertEquals("cleared: back to the app's", 40f, s.height("korean", "symbols"))
        assertEquals("the app", s.explain("korean", "symbols", s.draft().workspace!!.groups.single { it.id == "symbols" }.placements.first().buttonId)["layout.keyHeightDp"])
    }

    @Test fun theAppsFeedbackAndTimingReachBuiltInKeyboardsUnlessSomethingLowerSetsThem() {
        val s = svc()
        s.setAppFeedback(FeedbackProfile(haptic = false, sound = true)).ok()
        s.setAppInteraction(InteractionTiming(longPressMs = 700)).ok()
        val latin = s.compiled().keyboard("english").groups.getValue("latin").keys.first { it.buttonId == "key-a" }
        assertFalse("the app turned haptics off", latin.feedback.haptic)
        assertTrue(latin.feedback.sound)
        assertEquals(700L, latin.timing.longPressMs)
        val board = s.compiled().keyboard("communication").groups.getValue("aac-board").keys.first()
        assertTrue("the board still speaks (its own profile)", board.feedback.speak)
        assertFalse("and follows the app for haptics", board.feedback.haptic)

        s.setGroupFeedbackOverride("latin", FeedbackProfile(haptic = true)).ok()
        assertTrue(s.compiled().keyboard("english").groups.getValue("latin").keys.first { it.buttonId == "key-a" }.feedback.haptic)
        assertEquals("the app", s.explain("english", "latin", "key-a")["feedback.sound"])
        assertEquals("the app", s.explain("english", "latin", "key-a")["interaction.longPressMs"])

        s.setAppFeedback(FeedbackProfile()).ok()
        assertNull("an empty app feedback is removed, not stored", s.draft().workspace!!.app.feedback)
    }

    @Test fun heightsAPersonCantUseAreRefusedAndNothingIsSaved() {
        val s = svc()
        val before = s.draftJson()
        for (h in listOf(10f, 200f, Float.NaN)) {
            val r = s.setAppKeyHeight(h)
            assertTrue("$h: $r", r is EditResult.Rejected && r.report.errors.any { it.rule == "VAL-032" })
        }
        assertTrue(s.setGroupKeyHeight("latin", 12f) is EditResult.Rejected)
        assertTrue(s.setKeyboardKeyHeight("no-such-keyboard", 40f) is EditResult.Unavailable)
        assertEquals(before, s.draftJson())
    }

    @Test fun theAppsSettingsBelongToThePersonAndNeverTravelWithAKeyboard() {
        val s = svc()
        s.setAppKeyHeight(40f).ok()
        s.setAppFeedback(FeedbackProfile(sound = true)).ok()
        val exported = s.exportKeyboard("english") as ExportResult.Exported
        assertFalse(exported.json.contains("keyHeightDp"))
        assertFalse(exported.json.contains("\"app\""))
    }

    /** D65 (owner, 15 October: spacing too): the app's key spacing reaches every layout without gaps of its own. */
    @Test fun theAppsKeySpacingReachesLayoutsWithoutTheirOwnGaps() {
        val s = svc()
        fun gaps(kb: String, g: String) = s.compiled().keyboard(kb).groups.getValue(g).let { it.horizontalGap to it.verticalGap }
        assertEquals("unchanged by default", 4f to 6f, gaps("english", "latin"))
        assertEquals("the board's own gaps", 8f to 8f, gaps("communication", "aac-board"))
        s.setAppKeySpacing(3f).ok()
        assertEquals(3f to 3f, gaps("english", "latin"))
        assertEquals(3f to 3f, gaps("korean", "hangul"))
        assertEquals("a layout's own gaps win", 8f to 8f, gaps("communication", "aac-board"))
        val boardLayout = s.draft().workspace!!.groups.single { it.id == "aac-board" }.layoutId
        s.setLayoutSpacing(boardLayout, null, null, 4f).ok()
        assertEquals("emptied: follows the app", 3f to 3f, gaps("communication", "aac-board"))
        assertTrue(s.setAppKeySpacing(70f) is EditResult.Rejected)
        s.setAppKeySpacing(null).ok()
        assertEquals(4f to 6f, gaps("english", "latin"))
    }

    /** D66, D77: the key preview is on unless the person turns it off; it reaches the keyboard and never travels with one. */
    @Test fun theKeyPreviewIsOnUntilTurnedOff() {
        val s = svc()
        assertTrue(s.compiled().keyPreview)
        s.setAppKeyPreview(false).ok()
        assertFalse(s.compiled().keyPreview)
        assertFalse((s.exportKeyboard("english") as ExportResult.Exported).json.contains("keyPreview"))
        s.setAppKeyPreview(null).ok()
        assertTrue(s.compiled().keyPreview)
    }

    @Test fun eachChangeIsOneUndoableStep() {
        val s = svc()
        s.setAppKeyHeight(40f).ok()
        assertTrue(s.canUndo())
        s.undo()
        assertNull(s.draft().workspace!!.app.keyHeightDp)
    }
}
