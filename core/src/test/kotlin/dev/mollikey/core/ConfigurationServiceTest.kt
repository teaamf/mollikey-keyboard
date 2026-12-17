package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.CompiledBundle
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.config.*
import dev.mollikey.core.model.Codec
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ConfigurationServiceTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun service(dir: File = tmp.root) = LocalConfigurationService(GenerationStore(dir)) { Templates.workspace() }

    @Test fun freshServiceUsesBuiltInsAndABuiltInDraft() {
        val s = service()
        assertEquals(ActiveConfiguration.Source.BUILT_IN, s.active().source)
        assertTrue(s.draft().bundle != null)
        assertEquals(Codec.encode(Templates.workspace()), s.draftJson())
    }

    @Test fun invalidDraftIsSavedButNeverActivated() {
        val s = service()
        s.activate()
        val activeBefore = s.active()
        val broken = s.draftJson().replace("\"navigate-home\"", "\"missing-effect\"").replaceFirst("\"id\": \"missing-effect\"", "\"id\": \"navigate-home\"")
        assertTrue((s.saveDraftJson(broken) as CheckResult.Checked).report.errors.isNotEmpty())
        assertEquals(broken, s.draftJson())                          // author's work is kept
        assertTrue(s.activate() is ActivateResult.Invalid)
        assertEquals(activeBefore, s.active())                       // running keyboard unchanged
        assertTrue(s.saveDraftJson("not json") is CheckResult.Unreadable)
        assertTrue(s.activate() is ActivateResult.Unreadable)
    }

    @Test fun editsThatWouldBreakTheDraftAreRejectedAndNotSaved() {
        val s = service()
        val before = s.draftJson()
        val r = s.edit { ws -> ws.copy(effects = emptyList()) }
        assertTrue(r is EditResult.Rejected)
        assertEquals(before, s.draftJson())
    }

    @Test fun typedEditsAndDetachCopy() {
        val s = service()
        assertTrue(s.setLabel("delete", "Del", "Delete key") is EditResult.Applied)
        assertEquals(6, s.usage("delete")!!.placements.size)
        val d = s.detachCopy("latin", 2, 17) as EditResult.Applied
        assertEquals("delete-copy", d.createdId)
        assertTrue(s.setStyle(d.createdId!!, "#FFB00020", null) is EditResult.Applied)
        assertEquals(5, s.usage("delete")!!.placements.size)
        assertTrue(s.explain("english", "latin", "delete-copy")["style.background"]!!.contains("override"))
        assertTrue(s.detachCopy("latin-fr", 0, 0) is EditResult.Unavailable)
    }

    @Test fun activationNotifiesObserversAndUpdatesActive() {
        val s = service()
        val seen = mutableListOf<Int?>()
        val sub = s.observeActive { seen += it.generation }
        val r = s.activate() as ActivateResult.Activated
        assertEquals(listOf<Int?>(r.generation), seen)
        assertEquals(ActiveConfiguration.Source.ACTIVE, s.active().source)
        sub.cancel(); s.activate()
        assertEquals(1, seen.size)
    }

    @Test fun activeIsCachedAndReportsFallback() {
        val s = service()
        s.activate(); s.activate()
        val second = s.active()
        assertSame(second, s.active())
        // Corrupt both the compiled output and its source, so nothing can rebuild it (D30).
        File(tmp.root, "generations/${second.generation}.json").appendText("x")
        File(tmp.root, "generations/${second.generation}.source.json").appendText("x")
        val other = service()                                       // a new process reading the same storage
        assertEquals(ActiveConfiguration.Source.FALLBACK, other.active().source)
    }

    @Test fun storageFailureIsReportedNotThrown() {
        val dir = tmp.newFolder("store")
        val s = service(dir)
        File(dir, "generations").deleteRecursively()
        File(dir, "generations").writeText("not a directory")          // writes into it now fail
        val r = s.activate()
        assertTrue(r.toString(), r is ActivateResult.Failed)
    }

    @Test fun resetDraftRestoresBuiltIns() {
        val s = service()
        s.setLabel("key-q", "Q!", null)
        s.resetDraft()
        assertEquals(Codec.encode(Templates.workspace()), s.draftJson())
    }
}

/**
 * ACT-006, D30: the stored source is the durable truth, and the compiled output is a derivative of it. A derivative
 * that is outdated, corrupt or missing is rebuilt only from a verified, still-valid source; nothing is ever fabricated.
 */
class UpgradeTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun gen(n: Int, suffix: String) = File(tmp.root, "generations/$n$suffix")
    private fun service() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }

    private fun downgradeFormat(n: Int) {
        val f = gen(n, ".json")
        val old = f.readText().replace("\"format\":${CompiledBundle.FORMAT}", "\"format\":1")
        assertTrue(old != f.readText())
        f.writeText(old); gen(n, ".sha256").writeText(Compiler.sha256(old))
    }

    /** A user generation whose q key reads "Q!", so a rebuilt configuration is distinguishable from the built-ins. */
    private fun activateCustom(): Int {
        val s = service(); s.setLabel("key-q", "Q!", null)
        return (s.activate() as ActivateResult.Activated).generation
    }

    private fun assertUserConfiguration(a: ActiveConfiguration, n: Int) {
        assertEquals(ActiveConfiguration.Source.ACTIVE, a.source)
        assertEquals(n, a.generation)
        val q = a.bundle.keyboard("english").groups.getValue("latin").keys.first { it.buttonId == "key-q" }
        assertEquals("Q!", q.base.presentation.text)
    }

    @Test fun outdatedCompiledWithValidSourceIsRebuiltAndStored() {
        val n = activateCustom()
        val source = gen(n, ".source.json").readText()
        downgradeFormat(n)
        assertUserConfiguration(service().active(), n)
        assertEquals("the rebuilt derivative is stored in the current format", CompiledBundle.FORMAT, Compiler.decode(gen(n, ".json").readText()).format)
        assertEquals("the source is never rewritten", source, gen(n, ".source.json").readText())
    }

    @Test fun corruptCompiledWithVerifiedSourceIsRebuilt() {
        val n = activateCustom()
        gen(n, ".json").appendText("corrupted")
        assertUserConfiguration(service().active(), n)
    }

    @Test fun missingCompiledWithVerifiedSourceIsRebuilt() {
        val n = activateCustom()
        gen(n, ".json").delete(); gen(n, ".sha256").delete()
        assertUserConfiguration(service().active(), n)
    }

    @Test fun corruptedSourceIsNeverUsed() {
        val n = activateCustom()
        gen(n, ".json").appendText("corrupted")
        gen(n, ".source.json").writeText(gen(n, ".source.json").readText().replace("Q!", "Evil"))
        assertEquals(ActiveConfiguration.Source.BUILT_IN, service().active().source)
    }

    @Test fun sourceThatNoLongerCompilesNeverFabricatesAGeneration() {
        val first = activateCustom()
        val second = (service().activate() as ActivateResult.Activated).generation
        downgradeFormat(second)
        val invalid = Codec.encode(Templates.workspace().copy(keyboards = emptyList()))
        gen(second, ".source.json").writeText(invalid); gen(second, ".source.sha256").writeText(Compiler.sha256(invalid))
        val after = service().active()
        assertEquals("falls back to the previous known-good generation", ActiveConfiguration.Source.FALLBACK, after.source)
        assertEquals(first, after.generation)
    }

    @Test fun failedCompilationKeepsThePublishedGeneration() {
        val n = activateCustom()
        val s = service()
        s.saveDraftJson(Codec.encode(Templates.workspace().copy(keyboards = emptyList())))
        assertTrue(s.activate() !is ActivateResult.Activated)
        assertUserConfiguration(service().active(), n)
    }

    @Test fun legacyGenerationWithoutSourceHashIsRebuiltOnlyWhileItsCompiledOutputIsIntact() {
        val n = activateCustom()
        gen(n, ".source.sha256").delete()                      // as stored by builds before source hashes
        downgradeFormat(n)                                     // intact bytes vouch for the source
        assertUserConfiguration(service().active(), n)
        assertTrue("rebuilding records the source hash", gen(n, ".source.sha256").isFile)

        val m = activateCustom()
        gen(m, ".source.sha256").delete()
        gen(m, ".json").appendText("corrupted")                 // nothing vouches for this source
        val after = service().active()
        assertEquals(ActiveConfiguration.Source.FALLBACK, after.source)
        assertEquals(n, after.generation)
    }

    @Test fun outdatedGenerationWithoutSourceFallsBack() {
        val first = activateCustom()
        val second = (service().activate() as ActivateResult.Activated).generation
        downgradeFormat(second); gen(second, ".source.json").delete()
        val after = service().active()
        assertEquals(ActiveConfiguration.Source.FALLBACK, after.source); assertEquals(first, after.generation)
    }
}
