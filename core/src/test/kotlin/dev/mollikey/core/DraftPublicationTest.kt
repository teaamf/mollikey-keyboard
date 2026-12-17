package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.ActiveConfiguration
import dev.mollikey.core.config.CheckResult
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.DraftPublication
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.model.Codec
import dev.mollikey.core.templates.Templates
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DraftPublicationTest {
    @get:Rule val temp = TemporaryFolder()
    private val store by lazy { GenerationStore(temp.root) }
    private val config by lazy { LocalConfigurationService(store) { Templates.workspace() } }

    @Test fun aStaleVisualOrUntouchedJsonRequestCannotPublishAnotherWritersText() {
        val first = config.draftJson()
        val firstGeneration = (config.activate() as ActivateResult.Activated).generation
        val previous = config.draft()
        val replacement = "$first\n"
        config.saveDraftJson(replacement)
        val pending = config.draft()
        assertEquals(previous.bundle, pending.bundle)
        assertEquals(DraftPublication.READY, config.draftPublication(pending))
        assertEquals(DraftPublication.SUPERSEDED, config.draftPublication(previous))
        assertNull(config.activateIfCurrent(previous))
        val staleJson = config.activateJson(first, edited = false)
        assertTrue(staleJson.result is ActivateResult.Failed)
        assertFalse(staleJson.saved)
        assertEquals(firstGeneration, store.activeGeneration())
        assertEquals(replacement, config.draftJson())

        val newGeneration = (config.activateIfCurrent(pending) as ActivateResult.Activated).generation
        assertEquals(replacement, store.sourceOf(newGeneration))
        assertEquals(DraftPublication.ON, config.draftPublication(pending))
        assertNull(config.activateIfCurrent(pending))
        assertEquals(newGeneration, store.activeGeneration())
    }

    @Test fun explicitJsonActivationKeepsItsExactSubmissionAndReportsAWriteFailure() {
        val before = config.draftJson()
        val edited = "$before\n"
        val blocked = File(temp.root, ".workspace.json.tmp")
        assertTrue(blocked.mkdir())
        val failed = config.activateJson(edited, edited = true)
        assertFalse(failed.saved)
        val refusal = failed.result as ActivateResult.Failed
        assertEquals(ActivateResult.StorageFailure.SAVE_DRAFT, refusal.storage)
        assertEquals("Could not save your changes. Try Activate again.", refusal.message)
        assertEquals(before, config.draftJson())
        assertNull(store.activeGeneration())
        assertTrue(blocked.delete())

        val submitted = config.activateJson(edited, edited = true)
        assertTrue(submitted.saved)
        assertEquals(edited, store.sourceOf((submitted.result as ActivateResult.Activated).generation))
        val invalid = config.activateJson("{ not json", edited = true)
        assertTrue(invalid.saved)
        assertTrue(invalid.result is ActivateResult.Unreadable)
        assertEquals("{ not json", config.draftJson())
        assertEquals(edited, store.sourceOf(requireNotNull(store.activeGeneration())))
    }

    @Test fun failedPublicationKeepsTheSavedDraftAndPreviousKeyboardAvailableForRetry() {
        val published = config.activate() as ActivateResult.Activated
        val pending = config.draftJson() + "\n"
        val blocker = File(temp.root, ".ACTIVE.tmp")
        assertTrue(blocker.mkdir())
        val failed = config.activateJson(pending, edited = true)
        assertTrue(failed.saved)
        val refusal = failed.result as ActivateResult.Failed
        assertEquals(ActivateResult.StorageFailure.PUBLISH, refusal.storage)
        assertEquals("Your changes are saved. The keyboard still uses the previous version. Try again.", refusal.message)
        assertEquals(pending, config.draftJson())
        assertEquals(published.generation, config.active().generation)
        assertTrue(blocker.delete())
        val retried = config.activateJson(pending, edited = false).result as ActivateResult.Activated
        assertEquals(pending, store.sourceOf(retried.generation))
    }

    @Test fun anUnreadableJsonCheckAndAnUnreadableSavedDraftHaveDistinctOutcomes() {
        val invalid = "{ not json"
        assertFalse((config.check(invalid) as CheckResult.Unreadable).persisted)
        val saved = config.saveDraftJson(invalid) as CheckResult.Unreadable
        assertTrue(saved.persisted)
        assertEquals(invalid, config.draftJson())
        val large = " ".repeat(dev.mollikey.core.config.ConfigurationService.MAX_CONFIG_BYTES + 1)
        assertFalse((config.saveDraftJson(large) as CheckResult.Unreadable).persisted)
        assertEquals(invalid, config.draftJson())
    }

    @Test fun anUnreadableSavedDraftKeepsTheKeyboardAndBothHistoryStacksIntact() {
        val initial = config.draftJson()
        assertEquals(DraftPublication.ON, config.draftPublication(config.inspectDraft()))
        val published = config.activate() as ActivateResult.Activated
        config.nameNextChange("First edit")
        config.saveDraftJson(initial + "\n")
        config.nameNextChange("Second edit")
        config.saveDraftJson(initial + "\n\n")
        assertTrue(config.undo() is EditResult.Applied)
        val pending = config.inspectDraft()
        val onDisk = File(temp.root, "workspace.json")
        val preserved = File(temp.root, "preserved.json")
        assertTrue(onDisk.renameTo(preserved))
        assertTrue(onDisk.mkdir())

        assertFalse(config.inspectDraft().readable)
        assertFalse(config.draft().readable)
        assertEquals(DraftPublication.SUPERSEDED, config.draftPublication(pending))
        assertEquals(DraftPublication.REPAIR, config.draftPublication(config.inspectDraft()))
        assertNull(config.activateIfCurrent(pending))
        assertTrue(config.activate() is ActivateResult.Unreadable)
        assertFalse(config.activateJson(initial, edited = false).saved)
        assertTrue(config.undo() is EditResult.Unavailable)
        assertTrue(config.redo() is EditResult.Unavailable)
        assertEquals("First edit", config.undoLabel())
        assertEquals("Second edit", config.redoLabel())
        assertEquals(CheckResult.SaveFailed, config.saveDraftJson(initial))
        assertNull(config.retainedPackPayloads())
        assertEquals(published.generation, config.active().generation)
        assertEquals(initial + "\n", preserved.readText())
        assertTrue(onDisk.delete())
        assertTrue(preserved.renameTo(onDisk))
        assertTrue(config.redo() is EditResult.Applied)
        assertEquals(initial + "\n\n", config.draftJson())
        assertTrue(config.undo() is EditResult.Applied)
        assertEquals(initial + "\n", config.draftJson())
    }

    @Test fun anUnreadableActivePointerKeepsTheLiveSnapshotAndRefusesUncertainPublication() {
        val initial = config.draftJson()
        val published = config.activate() as ActivateResult.Activated
        val running = config.active()
        val pointer = File(temp.root, "ACTIVE")
        val original = File(temp.root, "saved-pointer")
        assertTrue(pointer.renameTo(original))
        assertTrue(pointer.mkdir())
        val cold = LocalConfigurationService(GenerationStore(temp.root)) { Templates.workspace() }

        assertEquals(running.bundle, config.active().bundle)
        assertEquals(published.generation, config.active().generation)
        assertEquals(ActiveConfiguration.Source.FALLBACK, config.active().source)
        assertTrue(config.active().activePointerUnreadable)
        assertEquals(published.generation, cold.active().generation)
        assertEquals(ActiveConfiguration.Source.FALLBACK, cold.active().source)
        assertTrue(cold.active().activePointerUnreadable)
        val receipt = File(temp.root, "generations/${published.generation}.published")
        assertTrue(receipt.delete())
        assertEquals("The cold fallback is now a known live snapshot", running.bundle, cold.active().bundle)
        assertEquals(published.generation, cold.active().generation)
        assertNull(config.retainedPackPayloads())
        assertNull(cold.retainedPackPayloads())
        val files = File(temp.root, "generations").list()!!.toSet()
        val attempt = config.activateJson(initial + "\n", edited = true)
        assertTrue(attempt.saved)
        assertEquals(ActivateResult.StorageFailure.PUBLISH, (attempt.result as ActivateResult.Failed).storage)
        assertEquals(files, File(temp.root, "generations").list()!!.toSet())
        assertEquals(published.generation.toString(), original.readText())
        assertTrue(pointer.delete())
        assertTrue(original.renameTo(pointer))
        assertFalse(config.active().activePointerUnreadable)
        assertFalse(cold.active().activePointerUnreadable)
        assertTrue(config.activate() is ActivateResult.Activated)
    }

    @Test fun explicitRecoveryPreservesAnUnreadableDraftAndExistingHistory() {
        val first = config.draftJson()
        config.saveDraftJson(first)
        val prior = config.activate() as ActivateResult.Activated
        config.nameNextChange("Later edit")
        config.saveDraftJson(first + "\n")
        val file = File(temp.root, "workspace.json")
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        val bytes = byteArrayOf(9, -1, 32)
        File(file, "fixture").writeBytes(bytes)

        assertEquals(CheckResult.SaveFailed, config.saveDraftJson(first))
        assertFalse(config.inspectDraft().readable)
        assertTrue(requireNotNull(config.draftFromActive()).readable)
        assertEquals(first, config.draftJson())
        assertEquals(prior.generation, config.active().generation)
        assertEquals("Later edit", config.undoLabel())
        val archived = temp.root.listFiles()!!.single { it.name.startsWith("recovered-draft-") }
        org.junit.Assert.assertArrayEquals(bytes, File(archived, "workspace.json/fixture").readBytes())
        val restarted = LocalConfigurationService(GenerationStore(temp.root)) { Templates.workspace() }
        assertEquals(first, restarted.draftJson())
        assertNull(restarted.retainedPackPayloads())
    }

    @Test fun anUnreadableRetainedGenerationSourcePreventsPayloadPruning() {
        val first = config.draftJson()
        val predecessor = (config.activate() as ActivateResult.Activated).generation
        assertTrue(config.activateJson(first + "\n", edited = true).result is ActivateResult.Activated)
        val source = File(temp.root, "generations/$predecessor.source.json")
        val preserved = File(temp.root, "saved-generation-source")
        assertTrue(source.renameTo(preserved))
        assertTrue(source.mkdir())
        val restarted = LocalConfigurationService(GenerationStore(temp.root)) { Templates.workspace() }
        assertNull(restarted.retainedPackPayloads())
        assertTrue(source.delete())
        assertTrue(preserved.renameTo(source))
        assertTrue(restarted.retainedPackPayloads() != null)
    }

    @Test fun aFailedUnreadableDraftReplacementKeepsItsOriginalBytesAndHistory() {
        val prior = config.draftJson()
        config.nameNextChange("Before the read failed")
        config.saveDraftJson(prior + "\n")
        val raw = File(temp.root, "workspace.json")
        val bytes = byteArrayOf(-1, 51)
        raw.writeBytes(bytes)
        val stagingBlocker = File(temp.root, ".draft-recovery-pending/.replacement.json.tmp")
        assertTrue(stagingBlocker.mkdirs())
        assertFalse(config.resetDraft().readable)
        assertEquals("Before the read failed", config.undoLabel())
        org.junit.Assert.assertArrayEquals(bytes, raw.readBytes())
        assertTrue(stagingBlocker.delete())
        assertTrue(config.resetDraft().readable)
        assertEquals(prior, config.draftJson())
        val archive = temp.root.listFiles()!!.single { it.name.startsWith("recovered-draft-") }
        org.junit.Assert.assertArrayEquals(bytes, File(archive, "workspace.json").readBytes())
    }

    @Test fun interruptedReplacementIsRecoverableAfterRestart() {
        val prior = config.draftJson()
        val pending = File(temp.root, ".draft-recovery-pending")
        assertTrue(pending.mkdir())
        val original = File(pending, "workspace.json")
        val bytes = byteArrayOf(-1, 54)
        original.writeBytes(bytes)
        File(pending, "replacement.json").writeText(prior + "\n")
        val restarted = LocalConfigurationService(GenerationStore(temp.root)) { Templates.workspace() }
        assertFalse(restarted.draft().readable)
        assertTrue(restarted.activate() is ActivateResult.Unreadable)
        assertNull(restarted.retainedPackPayloads())
        assertTrue(restarted.resetDraft().readable)
        assertEquals(prior, restarted.draftJson())
        val archive = temp.root.listFiles()!!.single { it.name.startsWith("recovered-draft-") }
        org.junit.Assert.assertArrayEquals(bytes, File(archive, "workspace.json").readBytes())
    }

    @Test fun failedDraftReplacementRetainsTheSourceHistoryAndPriorKeyboard() {
        val previous = config.activate() as ActivateResult.Activated
        val broken = "{ not json"
        config.nameNextChange("Begin repairs")
        config.saveDraftJson(broken)
        val blocker = File(temp.root, ".workspace.json.tmp")
        assertTrue(blocker.mkdir())
        for (replacement in listOf(config.resetDraft(), requireNotNull(config.draftFromActive()))) {
            assertFalse(replacement.readable)
            assertEquals("Could not save the replacement draft. Try again.", replacement.message)
            assertEquals(broken, config.draftJson())
            assertEquals("Begin repairs", config.undoLabel())
            assertEquals(previous.generation, config.active().generation)
        }
    }

    @Test fun recoveryFromTheLoadedFallbackKeepsItsExactSourceAndGeneration() {
        val original = config.draftJson()
        val first = (config.activate() as ActivateResult.Activated).generation
        val second = (config.activateJson("$original\n", edited = true).result as ActivateResult.Activated).generation
        for (suffix in listOf("json", "source.json")) {
            assertTrue(File(temp.root, "generations/$second.$suffix").delete())
        }
        val reopened = LocalConfigurationService(store) { Templates.workspace() }
        assertEquals(ActiveConfiguration.Source.FALLBACK, reopened.active().source)
        assertEquals(first, reopened.active().generation)
        val recovered = requireNotNull(reopened.draftFromActive())
        assertEquals(original, reopened.draftJson())
        assertEquals(DraftPublication.ON, reopened.draftPublication(recovered))
        assertNull(reopened.activateIfCurrent(recovered))
        assertEquals(second, store.activeGeneration())
        assertEquals(first, reopened.active().generation)
    }

    @Test fun anUnsavedUpgradeCannotClaimToBeOnEvenWithTheSameRuntimeBundle() {
        val builtIns = Templates.workspace()
        val old = Codec.encode(builtIns.copy(builtInVersion = builtIns.builtInVersion - 1))
        val published = config.activateJson(old, edited = true).result as ActivateResult.Activated
        val blocker = File(temp.root, ".workspace.json.tmp")
        assertTrue(blocker.mkdir())
        val preview = config.draft()
        assertEquals(config.active().bundle, preview.bundle)
        assertEquals(builtIns.builtInVersion, preview.workspace!!.builtInVersion)
        assertEquals(old, config.draftJson())
        assertEquals(DraftPublication.SAVE_REQUIRED, config.draftPublication(preview))
        assertNull(config.activateIfCurrent(preview))
        assertEquals(published.generation, store.activeGeneration())
        assertTrue(blocker.delete())

        val upgraded = config.draft()
        assertEquals(DraftPublication.READY, config.draftPublication(upgraded))
        val next = config.activateIfCurrent(upgraded) as ActivateResult.Activated
        assertEquals(config.draftJson(), store.sourceOf(next.generation))
        assertEquals(DraftPublication.ON, config.draftPublication(upgraded))
    }
}
