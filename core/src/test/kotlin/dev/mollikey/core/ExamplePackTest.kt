package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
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
import java.io.File

/**
 * D55: the example pack shipped in docs/examples: Latin letters write Elder Futhark runes by rules alone (no code),
 * on a keyboard that reuses the built-in letters. Built here, checked to install and type, and written to
 * build/example-packs so the docs copy can be refreshed from it.
 */
class ExamplePackTest {
    @get:Rule val tmp = TemporaryFolder()

    private val runes = listOf(
        "th" to "ᚦ", "ng" to "ᛜ", "ei" to "ᛇ", "f" to "ᚠ", "u" to "ᚢ", "a" to "ᚨ", "r" to "ᚱ",
        "k" to "ᚲ", "c" to "ᚲ", "q" to "ᚲ", "g" to "ᚷ", "w" to "ᚹ", "v" to "ᚹ", "h" to "ᚺ",
        "n" to "ᚾ", "i" to "ᛁ", "y" to "ᛁ", "j" to "ᛃ", "p" to "ᛈ", "z" to "ᛉ", "s" to "ᛊ",
        "t" to "ᛏ", "b" to "ᛒ", "e" to "ᛖ", "m" to "ᛗ", "l" to "ᛚ", "o" to "ᛟ", "d" to "ᛞ",
        "x" to "ᚲᛊ",
    ).map { (f, t) -> TextRule(f, t) }

    private fun pack() = PackArchive.write(
        id = "org.mollikey.example.runes", name = "Runes (example)", packVersion = 1,
        licence = "CC0-1.0", attribution = "MolliKey example",
        description = "An example of a language made of rules: Latin letters write Elder Futhark runes (th → ᚦ, ng → ᛜ).",
        workspace = Workspace(
            writingSystems = listOf(WritingSystem("runic", "Runr", TextDirection.LTR, name = "Runic")),
            languageProfiles = listOf(LanguageProfile("runes", "x-runes", listOf("runic"), InputMethodKind.RULES, name = "Runes", rules = runes)),
            keyboards = listOf(Keyboard("runes", "Runes", listOf("latin", "symbols"), listOf("case", "caps-lock"), "runes", "standard", "dark", toolbarGroupId = "toolbar")),
        ),
        words = mapOf("x-runes" to listOf("ᚠᚢᚦᚨᚱᚲ" to 10, "ᚱᚢᚾᚨ" to 8, "ᛁᛖᛊ" to 5)
            .joinToString("\n", postfix = "\n") { "${it.first}\t${it.second}" }),
    )

    @Test fun theExamplePackInstallsAndWritesRunes() {
        val bytes = pack()
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }
        val r = s.installPack(bytes) as? PackResult.Installed ?: error("not installed: ${s.installPack(bytes)}")
        assertEquals("org.mollikey.example.runes", r.pack.id)
        val ed = FakeEditor(); val c = KeyboardSession(s.draft().bundle!!, "runes", ed, FakePlatform())
        c.type("thing"); c.selectCandidate(0)
        assertEquals("ᚦᛁᛜ", ed.visible)
        File("build/example-packs").apply { mkdirs() }.resolve("runes-example.mollikey").writeBytes(bytes)
    }
}
