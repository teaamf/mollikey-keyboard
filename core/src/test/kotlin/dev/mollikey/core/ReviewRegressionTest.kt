package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.edit.AssetEditing
import dev.mollikey.core.edit.Packs
import dev.mollikey.core.edit.Refusal
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.EditorPort
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import dev.mollikey.core.validation.Validator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReviewRegressionTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun invalidAppTimingsAreRefusedWithoutChangingTheDraft() {
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
        val before = s.draftJson()
        for (timing in listOf(
            InteractionTiming(longPressMs = -1), InteractionTiming(doubleTapMs = 1001),
            InteractionTiming(repeatIntervalMs = 0), InteractionTiming(repeatInitialDelayMs = 99),
            InteractionTiming(swipeMinDp = 0f), InteractionTiming(touchSlopDp = Float.NaN),
        )) {
            val result = s.setAppInteraction(timing)
            assertTrue("$timing: $result", result is EditResult.Rejected && result.report.errors.any { it.rule == "VAL-012" })
            assertEquals(before, s.draftJson())
        }
        assertTrue(s.setAppInteraction(InteractionTiming(longPressMs = 150, repeatIntervalMs = 20)) is EditResult.Applied)
    }

    @Test fun theAppCannotChooseASoundFileAndSystemClickTogether() {
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
        val before = s.draftJson()
        val result = s.setAppFeedback(FeedbackProfile(sound = true, soundAssetId = "audio-chime", systemClick = true))
        assertTrue(result is EditResult.Rejected && result.report.errors.any { it.rule == "VAL-026" })
        assertEquals(before, s.draftJson())
        assertTrue(s.setAppFeedback(FeedbackProfile(sound = true, soundAssetId = "audio-chime")) is EditResult.Applied)
    }

    @Test fun appSoundReferencesAreRewrittenReportedAndKeptWhenTheirPackIsRemoved() {
        val asset = Asset("pack-tone", AssetType.AUDIO, "audio/wav", "builtin/tone.wav")
        val ref = ObjectRef(Kind.ASSET, asset.id)
        val ws = Templates.workspace().let { it.copy(
            assets = it.assets + asset,
            app = AppSettings(feedback = FeedbackProfile(sound = true, soundAssetId = asset.id)),
            packs = listOf(InstalledPack("org.example.tone", "Tone", 1, "CC0-1.0", objects = listOf("ASSET:${asset.id}"))),
        ) }
        assertTrue(Validator.validate(ws).isActivatable)
        val usage = AssetEditing.usage(ws, asset.id)
        assertTrue(usage.app)
        assertEquals("used by the app", usage.describe())
        try { AssetEditing.delete(ws, asset.id); fail("the app still uses this sound") } catch (e: Refusal) { assertTrue(e.message!!.contains("the app")) }

        val renamed = References.rewrite(ws, { _, id -> "renamed-$id" })
        assertEquals("renamed-${asset.id}", renamed.app.feedback!!.soundAssetId)
        assertTrue(Validator.validate(renamed).isActivatable)
        val (removed, kept) = Packs.remove(ws, "org.example.tone")
        assertEquals(listOf(ref), kept)
        assertTrue(removed.assets.any { it.id == asset.id })
        assertTrue(removed.packs.isEmpty())
        assertTrue(Validator.validate(removed).isActivatable)
    }

    @Test fun fieldRestartsRemoveOnlyAutomaticCapitals() {
        val ws = Templates.workspace().copy(app = AppSettings(autoCapitalize = true))
        val bundle = (Compiler.compile(ws) as CompileResult.Ok).bundle
        val editor = FakeEditor().apply { sentenceCaps = true }
        var sensitive = false
        val port = object : EditorPort by editor { override val isSensitive get() = sensitive }
        val session = KeyboardSession(bundle, "english", port, FakePlatform())
        session.resetForNewField()
        assertEquals("upper", session.state.values["case"])
        sensitive = true; session.fieldRestarted()
        assertEquals("automatic capital removed for a password", "lower", session.state.values["case"])
        session.tap("a")
        assertEquals("a", editor.visible)

        editor.committed.clear(); sensitive = false; session.resetForNewField()
        assertEquals("upper", session.state.values["case"])
        editor.sentenceCaps = false; session.fieldRestarted()
        assertEquals("a field no longer asking for capitals", "lower", session.state.values["case"])

        editor.sentenceCaps = true; session.resetForNewField()
        session.tap("⇧"); session.tap("⇧")
        sensitive = true; session.fieldRestarted()
        assertEquals("explicit Shift is still the person's choice", "upper", session.state.values["case"])
        session.resetForNewField()
        assertEquals("new fields start fresh", "lower", session.state.values["case"])
    }
}
