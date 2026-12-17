package dev.mollikey.core

import dev.mollikey.core.assets.DirectoryAssetStore
import dev.mollikey.core.assets.KeyboardArchive
import dev.mollikey.core.bridge.Capability
import dev.mollikey.core.bridge.PluginProtocol
import dev.mollikey.core.bridge.Suggestion
import dev.mollikey.core.bridge.SuggestionRequest
import dev.mollikey.core.bridge.WordStore
import dev.mollikey.core.edit.KeyboardPackage
import dev.mollikey.core.edit.KeyboardPackages
import dev.mollikey.core.edit.PackArchive
import dev.mollikey.core.edit.Packs
import dev.mollikey.core.model.Codec
import dev.mollikey.core.model.InstalledPack
import dev.mollikey.core.model.PackPayloadRef
import dev.mollikey.core.model.TextSanitizer
import dev.mollikey.core.model.Workspace
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SliceB2CoreHardeningTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, bytes) in entries) {
                z.putNextEntry(ZipEntry(name))
                if (!name.endsWith("/")) z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun tryCreateSymlink(link: File, target: File): Boolean = try {
        link.parentFile?.mkdirs()
        Files.createSymbolicLink(link.toPath(), target.toPath())
        true
    } catch (_: UnsupportedOperationException) {
        false
    } catch (_: java.nio.file.FileSystemException) {
        false
    }

    @Test
    fun wordStoreRefusesTraversalLanguageKeysIncludingPrivateUse() {
        val root = tmp.newFolder("words")
        val store = WordStore(root)
        val evilFile = File(tmp.root, "evil.txt").apply { writeText("secret\t99\n") }

        val badTags = listOf(
            "x-../../evil",
            "x-../../",
            "x-..\\evil",
            "../evil",
            "en-../../evil",
            "..",
            ".",
            "x-",
            "",
            "   ",
            "en\u0000",
            "x-foo/bar",
        )
        for (bad in badTags) {
            assertThrows("key($bad) must be refused", IllegalArgumentException::class.java) {
                WordStore.key(bad)
            }
            assertThrows("mine($bad) must be refused", IllegalArgumentException::class.java) {
                store.mine(bad)
            }
            assertThrows("addMine($bad) must be refused", IllegalArgumentException::class.java) {
                store.addMine(bad, "injected")
            }
            assertThrows("lexicon($bad) must be refused", IllegalArgumentException::class.java) {
                store.lexicon(bad)
            }
        }
        assertEquals("secret\t99\n", evilFile.readText())
        assertEquals(listOf("x-mine"), listOf(WordStore.key("x-mine")))
        assertEquals("en", WordStore.key("en-GB"))
    }

    @Test
    fun wordStoreStageAndCheckPayloadRefuseTraversalKeys() {
        val root = tmp.newFolder("words-stage")
        val store = WordStore(root)
        val badWords = mapOf("x-../../evil" to "bad\t10\n")
        val digest = dev.mollikey.core.assets.PackPayloads.digest(badWords, emptyMap())
        val pack = InstalledPack(
            id = "org.example.bad",
            name = "Bad",
            version = 1,
            licence = "CC0",
            wordLanguages = listOf("x-../../evil"),
            payloadDigest = digest,
        )
        assertThrows(IOException::class.java) {
            store.stage(pack, badWords, emptyMap())
        }
        assertFalse(File(root, "evil.txt").exists())
    }

    @Test
    fun wordStoreAndDirectoryAssetStoreRefuseSymlinks() {
        val outside = tmp.newFolder("outside")
        val secret = File(outside, "secret.txt").apply { writeText("topsecret\t100\n") }

        val wordsRoot = tmp.newFolder("ws-symlink")
        val mineLink = File(wordsRoot, "mine/en.txt")
        Assume.assumeTrue("OS allows creating symlinks in temp dir", tryCreateSymlink(mineLink, secret))

        val store = WordStore(wordsRoot)
        assertThrows(IOException::class.java) { store.mine("en") }
        assertThrows(IOException::class.java) { store.lexicon("en") }
        assertThrows(IOException::class.java) { store.addMine("en", "hello") }
        assertEquals("topsecret\t100\n", secret.readText())

        val packsDirLink = File(wordsRoot, "packs/org.example.sym")
        assertTrue(tryCreateSymlink(packsDirLink, outside))
        assertThrows(IOException::class.java) { store.pinyinLexicon() }
        assertThrows(IOException::class.java) {
            store.synchronizePacks(emptyList(), setOf(PackPayloadRef("org.example.other", null)))
        }
        assertTrue("Symlink target directory must never be deleted", secret.exists())

        val assetRoot = tmp.newFolder("assets-symlink")
        val assetLink = File(assetRoot, "user/abcdef123456.png")
        assertTrue(tryCreateSymlink(assetLink, secret))
        val assetStore = DirectoryAssetStore(assetRoot)
        assertNull("DirectoryAssetStore.read must refuse symlink", assetStore.read("user/abcdef123456.png"))
        assertFalse("DirectoryAssetStore.exists must refuse symlink", assetStore.exists("user/abcdef123456.png"))
        assertThrows(IOException::class.java) {
            assetStore.write("user/abcdef123456.png", byteArrayOf(1, 2, 3))
        }
        assertEquals("topsecret\t100\n", secret.readText())
    }

    @Test
    fun packAndKeyboardArchiveCountDirectoryEntriesTowardMaxEntries() {
        val packDirs = (0 until 513).map { "dir$it/" to ByteArray(0) }.toTypedArray()
        val packZip = zip(*packDirs, "pack.json" to "{}".toByteArray(), "configuration.json" to "{}".toByteArray())
        val packResult = PackArchive.read(packZip)
        assertTrue("PackArchive must count directory entries toward MAX_ENTRIES", packResult is PackArchive.Read.Refused)
        assertTrue((packResult as PackArchive.Read.Refused).problems.any { "too many files" in it })

        val archiveDirs = (0 until KeyboardArchive.MAX_ENTRIES + 1).map { "dir$it/" to ByteArray(0) }.toTypedArray()
        val archiveZip = zip(*archiveDirs, "manifest.json" to "{}".toByteArray(), "configuration.json" to "{}".toByteArray())
        val archiveResult = KeyboardArchive.read(archiveZip)
        assertTrue("KeyboardArchive must count directory entries toward MAX_ENTRIES", archiveResult is KeyboardArchive.Read.Refused)
        assertTrue((archiveResult as KeyboardArchive.Read.Refused).problems.any { "too many files" in it })
    }

    @Test
    fun packArchiveValidatesSpdxLicencesAndRejectsProseOrBidi() {
        val valid = listOf(
            "CC0",
            "CC0-1.0",
            "MIT",
            "Apache-2.0",
            "BSD-3-Clause",
            "CC-BY-SA-4.0",
            "(MIT OR Apache-2.0) AND BSD-3-Clause",
            "Apache-2.0 WITH LLVM-exception",
            "LicenseRef-Custom-1",
            "DocumentRef-doc:LicenseRef-custom",
            "GPL-3.0+",
        )
        for (lic in valid) {
            assertTrue("Expected valid SPDX '$lic'", PackArchive.isValidSpdxLicence(lic))
            val bytes = PackArchive.write("org.example.lic", "Valid", 1, lic, null, Workspace())
            assertTrue("PackArchive.read should accept '$lic'", PackArchive.read(bytes) is PackArchive.Read.Ok)
        }

        val invalid = listOf(
            "",
            "   ",
            "CC0\u202E",
            "MIT\n",
            "MIT\tOR\tISC",
            "Free to use for anything!",
            "All rights reserved.",
            "Public domain",
            "MIT OR",
            "OR MIT",
            "()",
            "((MIT)",
            "MIT and Apache-2.0",
            "NONE",
            "NOASSERTION",
            "MIT WITH Apache-2.0+",
            "(MIT OR Apache-2.0) WITH Exception",
        )
        for (lic in invalid) {
            assertFalse("Expected invalid SPDX '$lic'", PackArchive.isValidSpdxLicence(lic))
            val bytes = PackArchive.write("org.example.lic", "Bad", 1, lic, null, Workspace())
            val read = PackArchive.read(bytes)
            assertTrue("PackArchive.read must refuse '$lic'", read is PackArchive.Read.Refused)
        }
    }

    @Test
    fun packInstallStripsControlAndBidiFromMetadata() {
        val bytes = PackArchive.write(
            id = "org.example.bidi",
            name = "Good\u202E\u0007Name",
            packVersion = 1,
            licence = "CC0-1.0",
            attribution = "Maker\u0000\u2066Name",
            workspace = Workspace(),
            description = "Line\nbreak\u200F",
        )
        val ok = PackArchive.read(bytes) as PackArchive.Read.Ok
        val installed = Packs.install(Templates.workspace(), ok.pack)
        val record = installed.workspace.packs.single { it.id == "org.example.bidi" }
        assertEquals("GoodName", record.name)
        assertEquals("MakerName", record.attribution)
        assertEquals("Linebreak", record.description)

        val blankAfterStrip = PackArchive.write(
            id = "org.example.blankname",
            name = "\u202E\u0007\u200F",
            packVersion = 1,
            licence = "CC0-1.0",
            attribution = null,
            workspace = Workspace(),
        )
        val installedBlank = Packs.install(Templates.workspace(), (PackArchive.read(blankAfterStrip) as PackArchive.Read.Ok).pack)
        assertEquals("org.example.blankname", installedBlank.workspace.packs.single { it.id == "org.example.blankname" }.name)
    }

    @Test
    fun pluginProtocolHardensBoundsControlCharsBidiAndPreservesZwnjZwj() {
        val req = SuggestionRequest("hel", null, "en", 3, setOf(Capability.COMPLETION))

        // Enforce maxResults > 0
        assertTrue(PluginProtocol.answer(req.copy(maxResults = 0), listOf("hello"), listOf("COMPLETION")).isEmpty())
        assertTrue(PluginProtocol.answer(req.copy(maxResults = -5), listOf("hello"), listOf("COMPLETION")).isEmpty())

        // Cap raw iteration before mapping: 64 blank entries followed by a valid entry at index 64 must not be reached
        val manyTexts = MutableList(1000) { " " }.apply { this[PluginProtocol.MAX_RAW_ANSWERS] = "hello" }
        val manyKinds = List(1000) { "COMPLETION" }
        assertTrue(
            "Raw iteration must stop at MAX_RAW_ANSWERS",
            PluginProtocol.answer(req, manyTexts, manyKinds).isEmpty(),
        )

        // Strip Cc + explicit bidi, preserve ZWNJ (U+200C) and ZWJ (U+200D), drop > 128 chars
        val zwnjWord = "می\u200Cخواهم"
        val zwjEmoji = "👨\u200D👩\u200D👧"
        val dirty = "\u0000\u0007\u061C\u200E\u200F\u202A\u202E\u2066\u2069hello\u007F\u009F"
        val tooLong = "a".repeat(129)
        val exact128 = "b".repeat(128)
        val onlyBidi = "\u202E\u200F\u0007"
        val result = PluginProtocol.answer(
            req.copy(maxResults = 10),
            listOf(dirty, zwnjWord, zwjEmoji, tooLong, exact128, onlyBidi),
            listOf("COMPLETION", "COMPLETION", "COMPLETION", "COMPLETION", "COMPLETION", "COMPLETION"),
        )
        assertEquals(listOf("hello", zwnjWord, zwjEmoji, exact128), result.map { it.text })
        assertTrue(result[1].text.contains('\u200C'))
        assertTrue(result[2].text.contains('\u200D'))
    }

    @Test
    fun textSanitizerPreservesZwjAndZwnjWhileStrippingControlAndBidi() {
        val input = "A\u0000B\u001FC\u007FD\u009FE\u061CF\u200EG\u200FH\u202AI\u202EJ\u2066K\u2069L\u200CM\u200DN"
        assertEquals("ABCDEFGHIJKL\u200CM\u200DN", TextSanitizer.stripControlAndBidi(input))
    }

    @Test
    fun wordStoreLearnRefusesTraversalAndInstallPackSanitizesUndoLabel() {
        val wordsRoot = tmp.newFolder("words-learn")
        val store = WordStore(wordsRoot)
        assertThrows(IllegalArgumentException::class.java) {
            store.learn("x-../../evil", "word", null)
        }
        assertTrue(File(wordsRoot, "learned").listFiles().isNullOrEmpty())

        val genRoot = tmp.newFolder("cfg-gen")
        val cfg = dev.mollikey.core.config.LocalConfigurationService(
            store = dev.mollikey.core.activation.GenerationStore(genRoot),
            packPayloadStore = store,
        ) { Templates.workspace() }
        val packBytes = PackArchive.write(
            id = "org.example.undoname",
            name = "Dirty\u202E\u0007Pack",
            packVersion = 1,
            licence = "CC0-1.0",
            attribution = null,
            workspace = Workspace(),
        )
        val result = cfg.installPack(packBytes)
        assertTrue(result is dev.mollikey.core.config.PackResult.Installed)
        assertEquals("Installed DirtyPack", cfg.undoLabel())
    }
}
