package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.config.PackResult
import dev.mollikey.core.edit.PackArchive
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * D55: packs are data for the app's skeleton. An invented language arrives as one file (rules, a keyboard using the
 * built-in letters, words); it installs read-only, updates in place, and leaves what the person's own things still use.
 */
class PackTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun svc() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
    private fun EditResult.ok(): EditResult.Applied = this as? EditResult.Applied ?: error("expected Applied, got $this")

    private fun inventedPack(version: Int = 1, rules: List<TextRule> = listOf(TextRule("sh", "ϣ"), TextRule("a", "Ⲁ"))) = PackArchive.write(
        id = "org.example.invented", name = "Invented", packVersion = version, licence = "CC0-1.0", attribution = "Example makers",
        workspace = Workspace(
            languageProfiles = listOf(LanguageProfile("invented", "x-invented", inputMethod = InputMethodKind.RULES, name = "Invented", rules = rules)),
            keyboards = listOf(Keyboard("invented", "Invented", listOf("latin", "symbols"), listOf("case", "caps-lock"), "invented", "standard", "dark", toolbarGroupId = "toolbar")),
        ),
        words = mapOf("x-invented" to "ϣⲀ\t10\n"),
    )

    @Test fun anInventedLanguageArrivesAsOneFileAndTypesItsScript() {
        val s = svc()
        val r = s.installPack(inventedPack()) as? PackResult.Installed ?: error("not installed")
        assertEquals("CC0-1.0", r.pack.licence)
        assertEquals(mapOf("x-invented" to "ϣⲀ\t10\n"), r.words)
        assertTrue("its objects are read-only", ObjectRef(Kind.KEYBOARD, "invented") in s.readOnlyObjects())
        val ed = FakeEditor(); val c = KeyboardSession(s.draft().bundle!!, "invented", ed, FakePlatform())
        c.type("sha"); c.selectCandidate(0)
        assertEquals("ϣⲀ", ed.visible)
    }

    @Test fun aNewerVersionReplacesItAndAnOlderOneIsRefused() {
        val s = svc()
        s.installPack(inventedPack(1)) as PackResult.Installed
        val r2 = s.installPack(inventedPack(2, listOf(TextRule("sh", "ϣ"), TextRule("k", "Ⲕ")))) as? PackResult.Installed ?: error("update refused")
        assertEquals(2, r2.pack.version)
        val ws = s.draft().workspace!!
        assertEquals("one language, not two", 1, ws.languageProfiles.count { it.id.startsWith("invented") })
        assertEquals("k", ws.languageProfiles.first { it.id == "invented" }.rules.last().from)
        assertTrue(s.installPack(inventedPack(1)) is PackResult.Unavailable)
    }

    @Test fun removingKeepsWhatYourOwnThingsUse() {
        val s = svc()
        s.installPack(inventedPack()) as PackResult.Installed
        // Your own keyboard uses the pack's language.
        val mine = s.createKeyboard("Mine", "latin", declareNeededStates = true).ok().createdId!!
        s.setLanguageProfile(mine, "invented").ok()
        s.removePack("org.example.invented").ok()
        val ws = s.draft().workspace!!
        assertTrue("the pack is gone", ws.packs.isEmpty())
        assertTrue("its keyboard went", ws.keyboards.none { it.id == "invented" })
        assertTrue("the language your keyboard uses stayed, now yours", ws.languageProfiles.any { it.id == "invented" })
        assertFalse(ObjectRef(Kind.LANGUAGE_PROFILE, "invented") in s.readOnlyObjects())
        s.undo()
        assertEquals("undo puts the pack back", 1, s.draft().workspace!!.packs.size)
    }

    @Test fun yourObjectsAreNeverReplacedByAPacksOfTheSameName() {
        val s = svc()
        val mine = s.createLanguageProfile("Invented", "x-mine").ok().createdId!!
        // One of your own with the very id the pack uses.
        s.edit { ws -> ws.copy(languageProfiles = ws.languageProfiles.map { if (it.id == mine) it.copy(id = "invented") else it }) }.ok()
        val r = s.installPack(inventedPack()) as? PackResult.Installed ?: error("not installed")
        assertTrue(r.notes.any { "renamed" in it })
        val ws = s.draft().workspace!!
        assertEquals("x-mine", ws.languageProfiles.first { it.id == "invented" }.language)
        assertEquals("the pack's keyboard uses the pack's language", "invented-2", ws.keyboards.first { it.id == "invented" }.languageProfileId)
    }

    /** The device test for sharing a pack (D58) installs one that brings nothing yet; that must be allowed. */
    @Test fun aPackThatBringsNothingYetStillInstalls() {
        val s = svc()
        val bytes = PackArchive.write("org.example.shared", "Shared example", 1, licence = "CC0-1.0", attribution = null, workspace = Workspace())
        assertTrue(s.installPack(bytes) is dev.mollikey.core.config.PackResult.Installed)
        assertTrue(s.draft().workspace!!.packs.any { it.id == "org.example.shared" })
    }

    @Test fun aPackWithoutALicenceOrWithDamagedFilesIsRefused() {
        val noLicence = PackArchive.write("org.example.x", "X", 1, licence = " ", attribution = null, workspace = Workspace())
        assertTrue((svc().installPack(noLicence) as PackResult.Rejected).problems.any { "licence" in it })
        val bytes = inventedPack()
        val damaged = bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        assertTrue(svc().installPack(damaged) !is PackResult.Installed)
    }
}
