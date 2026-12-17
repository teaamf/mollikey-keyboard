package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.config.ActiveConfiguration
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * D42: what an older version left on a phone keeps working after an update. Emulator runs always started from fresh
 * data, so they never saw this; a real phone did (the editor refused to open on one VAL-025 error).
 */
class UpgradePathTest {
    @get:Rule val tmp = TemporaryFolder()
    private val old = javaClass.getResource("/drafts/builtin-before-d35.json")!!.readText()
    private fun service() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }

    @Test fun anOlderSavedDraftOpensUpgradedOnceWithANote() {
        File(tmp.root, "workspace.json").writeText(old)
        val first = service().draft()
        assertNotNull(first.workspace); assertNotNull(first.bundle)
        assertEquals(listOf<String>(), first.report!!.errors.map { it.rule })
        assertTrue(first.notes.any { "Shift" in it })
        val again = service().draft()
        assertTrue("upgraded once, saved: ${again.notes}", again.notes.isEmpty())
        assertNotNull(again.bundle)
    }

    @Test fun anOlderActivatedConfigurationStaysInUseAndCanBecomeTheDraft() {
        // As an older version left it: a verified source, and compiled output this version can't use (rebuilt from source).
        val gens = File(tmp.root, "generations").apply { mkdirs() }
        File(gens, "1.source.json").writeText(old); File(gens, "1.source.sha256").writeText(Compiler.sha256(old))
        File(gens, "1.json").writeText("{\"format\":1}"); File(gens, "1.sha256").writeText(Compiler.sha256("{\"format\":1}"))
        File(tmp.root, "ACTIVE").writeText("1")
        val s = service()
        assertEquals(ActiveConfiguration.Source.ACTIVE, s.active().source)
        val d = s.draftFromActive()!!
        assertNotNull(d.bundle); assertTrue(d.notes.any { "Shift" in it })
    }

    @Test fun aCleanInstallHasAUsableDraft() {
        val d = service().draft()
        assertNotNull(d.bundle); assertTrue(d.notes.isEmpty()); assertTrue(d.report!!.errors.isEmpty())
        assertNull("nothing activated yet", service().draftFromActive())
    }
}
