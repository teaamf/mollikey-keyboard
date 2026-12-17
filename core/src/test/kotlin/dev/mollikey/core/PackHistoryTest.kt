package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.assets.LatestPublication
import dev.mollikey.core.assets.PackPayloadStore
import dev.mollikey.core.assets.PackPayloads
import dev.mollikey.core.bridge.WordStore
import dev.mollikey.core.config.*
import dev.mollikey.core.edit.PackArchive
import dev.mollikey.core.language.PinyinLexicon
import dev.mollikey.core.model.*
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class PackHistoryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val id = "org.example.dictionary"
    private val first = "xiongmao\t熊猫\t99\n"
    private val second = "xiongmao\t熊貓\t99\n"
    private fun pack(version: Int, dictionary: String) = PackArchive.write(id, "Dictionary", version, "CC0-1.0", null,
        Workspace(), words = mapOf("en" to "panda\t9\n"), lexicons = mapOf("pinyin" to dictionary))
    private fun service(root: File, words: PackPayloadStore) = LocalConfigurationService(GenerationStore(root), packPayloadStore = words) { Templates.workspace() }
    private fun LocalConfigurationService.install(version: Int, text: String): InstalledPack =
        (installPack(pack(version, text)) as PackResult.Installed).pack
    private fun sync(s: ConfigurationService, words: WordStore) = words.synchronizePacks(s.draft().workspace!!.packs, s.retainedPackPayloads())
    private fun dictionary(words: WordStore) = words.pinyinLexicon().exact("xiongmao")

    @Test fun installUpdateAndRemoveRestoreTheirBytesThroughUndoAndRedo() {
        val words = WordStore(tmp.newFolder("words")); val s = service(tmp.newFolder("config"), words)
        var changes = 0
        val subscription = s.observeDraft { changes++ }
        val v1 = s.install(1, first); sync(s, words)
        assertEquals(listOf("熊猫"), dictionary(words))
        assertEquals(1, words.summary()["en"]!!.packs)
        assertTrue(s.undo() is EditResult.Applied); sync(s, words)
        assertTrue(dictionary(words).isEmpty()); assertEquals(0, words.summary()["en"]?.packs ?: 0)
        assertTrue(s.retainedPackPayloads()!!.contains(v1.payloadRef))
        assertTrue(s.redo() is EditResult.Applied); sync(s, words)
        assertEquals(listOf("熊猫"), dictionary(words))
        val v2 = s.install(2, second); sync(s, words)
        assertNotEquals(v1.payloadDigest, v2.payloadDigest)
        assertEquals(listOf("熊貓"), dictionary(words))
        s.undo(); sync(s, words); assertEquals(listOf("熊猫"), dictionary(words))
        s.redo(); sync(s, words); assertEquals(listOf("熊貓"), dictionary(words))
        assertTrue(s.removePack(id) is EditResult.Applied); sync(s, words); assertTrue(dictionary(words).isEmpty())
        s.undo(); sync(s, words); assertEquals(listOf("熊貓"), dictionary(words))
        s.redo(); sync(s, words); assertTrue(dictionary(words).isEmpty())
        assertEquals("install, update, remove and every history step notify the repository", 9, changes)
        subscription.cancel(); s.undo(); assertEquals(9, changes)
    }

    @Test fun currentPayloadSurvivesRestartAndStillTypesThroughTheKeyboard() {
        val wordRoot = tmp.newFolder("words"); val configRoot = tmp.newFolder("config")
        val s = service(configRoot, WordStore(wordRoot)); s.install(1, first)
        val restartedWords = WordStore(wordRoot); val restarted = service(configRoot, restartedWords)
        sync(restarted, restartedWords)
        val old = PinyinLexicon.installed
        try {
            PinyinLexicon.installed = restartedWords.pinyinLexicon()
            val editor = FakeEditor()
            val session = dev.mollikey.core.runtime.KeyboardSession(restarted.draft().bundle!!, "chinese-pinyin", editor, FakePlatform())
            session.type("xiongmao"); session.selectCandidate(0)
            assertEquals("熊猫", editor.visible)
        } finally { PinyinLexicon.installed = old }
    }

    @Test fun legacyPayloadIsKeptForUndoWhenAnUpdateAddsSnapshotStorage() {
        val wordRoot = tmp.newFolder("words"); val words = WordStore(wordRoot)
        words.installPack(id, mapOf("en" to "panda\t9\n"), mapOf("pinyin" to first))
        val configRoot = tmp.newFolder("config"); val s = service(configRoot, words)
        val legacy = InstalledPack(id, "Dictionary", 1, "CC0-1.0", wordLanguages = listOf("en"), lexicons = listOf("pinyin"))
        s.saveDraftJson(Codec.encode(Templates.workspace().copy(packs = listOf(legacy))))
        sync(s, words); assertEquals(listOf("熊猫"), dictionary(words))
        s.install(2, second); sync(s, words); assertEquals(listOf("熊貓"), dictionary(words))
        s.undo(); sync(s, words); assertEquals(listOf("熊猫"), dictionary(words))
        val restartedWords = WordStore(wordRoot); sync(service(configRoot, restartedWords), restartedWords)
        assertEquals("old metadata and old filenames remain readable", listOf("熊猫"), dictionary(restartedWords))
    }

    @Test fun failedPayloadWriteCannotReplaceTheDraftOrThePreviousDictionary() {
        val words = WordStore(tmp.newFolder("words")); var failWrites = false
        val sink = PackPayloadStore { p, w, l -> if (failWrites) throw IOException("disk full") else words.stage(p, w, l) }
        val s = service(tmp.newFolder("config"), sink)
        s.install(1, first); sync(s, words)
        val before = s.draftJson(); var changed = false
        s.observeDraft { changed = true }; failWrites = true
        val failure = s.installPack(pack(2, second)) as PackResult.Unavailable
        assertEquals("Could not save this pack. Try installing the pack file again.", failure.message)
        assertFalse(changed); assertEquals(before, s.draftJson())
        sync(s, words); assertEquals(listOf("熊猫"), dictionary(words))

        val blockedRoot = tmp.newFile("not-a-directory")
        val blocked = service(tmp.newFolder("blocked-config"), WordStore(blockedRoot))
        val empty = blocked.draftJson()
        assertTrue(blocked.installPack(pack(1, first)) is PackResult.Unavailable)
        assertEquals(empty, blocked.draftJson())
    }

    @Test fun historyPruningKeepsUndoRedoAndRecoveryPayloadsUntilTheyAreUnreachable() {
        val wordRoot = tmp.newFolder("words"); val words = WordStore(wordRoot); val configRoot = tmp.newFolder("config")
        val s = service(configRoot, words)
        val v1 = s.install(1, first); val v2 = s.install(2, second)
        s.undo(); sync(s, words)
        assertTrue("redo's payload is retained", s.retainedPackPayloads()!!.contains(v2.payloadRef))
        s.setAppKeyHeight(40f); sync(s, words)
        assertFalse("a new edit discards redo", File(wordRoot, "packs/$id/versions/${v2.payloadDigest}").exists())
        s.install(2, second)
        repeat(51) { s.setAppKeyHeight(if (it % 2 == 0) 41f else 40f) }
        sync(s, words)
        assertFalse("expired undo entries are collected", File(wordRoot, "packs/$id/versions/${v1.payloadDigest}").exists())
        assertTrue(File(wordRoot, "packs/$id/versions/${v2.payloadDigest}").isDirectory)

        s.activate(); s.removePack(id); s.activate()
        val restarted = service(configRoot, words); sync(restarted, words)
        assertTrue("fallback activation still needs the old dictionary", File(wordRoot, "packs/$id/versions/${v2.payloadDigest}").isDirectory)
        assertTrue(dictionary(words).isEmpty())
        restarted.activate(); sync(restarted, words)
        assertFalse("no activation or history reaches it now", File(wordRoot, "packs/$id/versions/${v2.payloadDigest}").exists())
    }

    @Test fun unreadableHistoryPreventsDestructiveCleanupAndJsonEditsNotify() {
        val words = WordStore(tmp.newFolder("words")); val s = service(tmp.newFolder("config"), words)
        val installed = s.install(1, first)
        var changes = 0; s.observeDraft { changes++ }
        s.saveDraftJson("unfinished JSON")
        assertEquals(1, changes); assertNull(s.retainedPackPayloads())
        words.synchronizePacks(emptyList(), null)
        assertTrue(s.undo() is EditResult.Applied); sync(s, words)
        assertTrue(s.retainedPackPayloads() == null) // The invalid draft is still reachable through redo.
        assertEquals(listOf("熊猫"), dictionary(words))
        assertEquals(installed.payloadDigest, s.draft().workspace!!.packs.single().payloadDigest)
    }

    @Test fun unreadablePriorGenerationKeepsTheActualDictionaryPayloadUntilReferencesAreKnown() {
        val wordRoot = tmp.newFolder("words")
        val configRoot = tmp.newFolder("config")
        val words = WordStore(wordRoot)
        val writer = service(configRoot, words)
        val installed = writer.install(1, first)
        val previous = (writer.activate() as ActivateResult.Activated).generation
        assertTrue(writer.removePack(id) is EditResult.Applied)
        assertTrue(writer.activate() is ActivateResult.Activated)

        val generations = File(configRoot, "generations")
        val moved = listOf("$previous.source.json", "$previous.source.sha256", "$previous.json").associateWith {
            File(generations, it).also { path -> assertTrue(path.renameTo(File(configRoot, it))) }
        }
        assertTrue(moved.getValue("$previous.json").mkdir())
        val payload = File(wordRoot, "packs/$id/versions/${installed.payloadDigest}/lexicon-pinyin.tsv")
        val restartedWords = WordStore(wordRoot)
        val restarted = service(configRoot, restartedWords)
        assertTrue(restarted.dictionaryPacks().isEmpty())
        assertNull(restarted.retainedPackPayloads())
        sync(restarted, restartedWords)
        assertEquals(first, payload.readText())

        assertTrue(moved.getValue("$previous.json").delete())
        for ((name, original) in moved) assertTrue(File(configRoot, name).renameTo(original))
        assertTrue(restarted.retainedPackPayloads()!!.contains(installed.payloadRef))
        assertTrue(restarted.activate() is ActivateResult.Activated)
        sync(restarted, restartedWords)
        assertFalse("Cleanup resumes once no eligible configuration needs the old payload", payload.exists())
    }

    @Test fun damagedOrUnsafeSnapshotsAreRefusedWithoutChangingTheSelectedDictionary() {
        val wordRoot = tmp.newFolder("words"); val words = WordStore(wordRoot); val s = service(tmp.newFolder("config"), words)
        val v1 = s.install(1, first); sync(s, words)
        val v2 = s.install(2, second)
        File(wordRoot, "packs/$id/versions/${v2.payloadDigest}/lexicon-pinyin.tsv").writeText("damaged")
        try { sync(s, words); fail("damaged snapshot accepted") } catch (_: IOException) { }
        assertEquals("the last usable selection stays", listOf("熊猫"), dictionary(words))
        try { words.synchronizePacks(listOf(v1.copy(payloadDigest = "../escape")), emptySet()); fail("unsafe path") } catch (_: IOException) { }
        val invalid = Templates.workspace().copy(packs = listOf(v1.copy(payloadDigest = "../escape")))
        assertFalse(dev.mollikey.core.validation.Validator.validate(invalid).isActivatable)
    }

    @Test fun payloadIdentityIsIndependentOfMapOrderAndSeparatesKinds() {
        assertEquals(PackPayloads.digest(linkedMapOf("en" to "one", "fr" to "deux"), emptyMap()),
            PackPayloads.digest(linkedMapOf("fr" to "deux", "en" to "one"), emptyMap()))
        assertNotEquals(PackPayloads.digest(mapOf("en" to "one"), emptyMap()), PackPayloads.digest(emptyMap(), mapOf("en" to "one")))
    }

    @Test fun anUnreadableDraftAfterRestartStillUsesTheActiveDictionary() {
        val wordRoot = tmp.newFolder("words"); val configRoot = tmp.newFolder("config")
        val words = WordStore(wordRoot); val s = service(configRoot, words)
        val installed = s.install(1, first)
        assertTrue(s.activate() is ActivateResult.Activated)
        s.saveDraftJson("unfinished JSON")
        val restartedWords = WordStore(wordRoot); val restarted = service(configRoot, restartedWords)
        assertEquals(listOf(installed), restarted.dictionaryPacks())
        restartedWords.synchronizePacks(restarted.dictionaryPacks(), restarted.retainedPackPayloads())
        assertEquals(listOf("熊猫"), dictionary(restartedWords))
    }

    @Test fun dictionaryRecoveryUsesTheGenerationActuallyLoaded() {
        val wordRoot = tmp.newFolder("words"); val configRoot = tmp.newFolder("config")
        val words = WordStore(wordRoot); val s = service(configRoot, words)
        val previous = s.install(1, first); s.activate()
        s.install(2, second)
        val generation = (s.activate() as ActivateResult.Activated).generation
        File(configRoot, "generations/$generation.json").appendText("damaged")
        File(configRoot, "generations/$generation.source.sha256").writeText("invalid")
        s.saveDraftJson("unfinished JSON")
        val restarted = service(configRoot, words)
        assertEquals(ActiveConfiguration.Source.FALLBACK, restarted.active().source)
        assertEquals(listOf(previous), restarted.dictionaryPacks())
        words.synchronizePacks(restarted.dictionaryPacks(), restarted.retainedPackPayloads())
        assertEquals(listOf("熊猫"), dictionary(words))
    }

    @Test fun anOlderLoadCannotPublishAfterANewerLoad() {
        var value = "seed"
        val publication = LatestPublication<String> { value = it }
        val old = publication.request(); val ready = CountDownLatch(1); val finish = CountDownLatch(1)
        val oldPublished = AtomicBoolean(true)
        val worker = Thread {
            ready.countDown()
            if (finish.await(5, TimeUnit.SECONDS)) oldPublished.set(publication.publishIfCurrent(old, "old"))
        }
        worker.start()
        try {
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            assertTrue(publication.publishIfCurrent(publication.request(), "new"))
        } finally { finish.countDown(); worker.join(5000) }
        assertFalse(worker.isAlive); assertFalse(oldPublished.get()); assertEquals("new", value)
    }
}
