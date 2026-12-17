package dev.mollikey.core.bridge

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import dev.mollikey.core.model.InstalledPack
import dev.mollikey.core.model.PackPayloadRef
import dev.mollikey.core.model.payloadRef
import dev.mollikey.core.assets.PackPayloadStore
import dev.mollikey.core.assets.PackPayloads
import dev.mollikey.core.assets.PathContainment

/**
 * D49, D55: where the word engine's lists live, as files on the phone (never in the keyboard configuration: they can be
 * large). Three kinds of list per language:
 * - mine: words the person added or imported;
 * - packs/<pack>: word lists that came with a pack, and its input method dictionaries (D60,
 *   `lexicon-<kind>.tsv`); immutable versions stay while configuration or history can still reach them;
 * - learned: only when the person turned learning on (off by default): how often each word they typed was used, and
 *   which word followed which. Kept in memory while typing and written when the keyboard goes away; erasable.
 *
 * Languages are keyed by their primary tag ("en" for en-GB), except languages of one's own ("x-…"), kept whole.
 */
class WordStore(private val root: File) : PackPayloadStore {
    private val mineDir get() = File(root, "mine")
    private val packsDir get() = File(root, "packs")
    private val learnedDir get() = File(root, "learned")
    private val cache = HashMap<String, Lexicon?>()
    private val pendingWords = HashMap<String, HashMap<String, Long>>()
    private val pendingPairs = HashMap<String, HashMap<String, Long>>()
    private var selectedPacks: List<InstalledPack>? = null

    private fun containedDir(dir: File): File = PathContainment.requireContainedNoSymlinks(root, dir)

    private fun containedFile(dir: File, name: String): File {
        containedDir(dir)
        return PathContainment.requireContainedNoSymlinks(dir, File(dir, name))
    }

    private fun verifyNoSymlinksInTree(file: File) {
        PathContainment.requireNoSymlink(file)
        if (file.isDirectory) {
            file.listFiles()?.forEach { verifyNoSymlinksInTree(it) }
        }
    }

    private fun packDirectories(): List<File> {
        val packs = containedDir(packsDir)
        return selectedPacks?.map(::directory)
            ?: packs.listFiles()?.filter {
                PathContainment.requireNoSymlink(it)
                it.isDirectory
            }?.sortedBy { it.name }.orEmpty()
    }

    private fun wordFiles(dir: File, language: String): List<File> {
        PathContainment.requireContainedNoSymlinks(root, dir)
        return dir.listFiles()?.filter {
            PathContainment.requireNoSymlink(it)
            it.isFile && it.extension == "txt" && runCatching { key(it.nameWithoutExtension) }.getOrNull() == language
        }.orEmpty()
    }

    @Synchronized
    fun lexicon(languageTag: String?): Lexicon? {
        val lang = key(languageTag ?: return null)
        if (!cache.containsKey(lang)) cache[lang] = build(lang)
        return cache[lang]
    }

    private fun build(lang: String): Lexicon? {
        val lists = ArrayList<Pair<Lexicon, Long>>()
        fun add(f: File, weight: Long) {
            PathContainment.requireNoSymlink(f)
            if (f.isFile) Lexicon.parse(f.readText()).takeIf { it.size > 0 }?.let { lists += it to weight }
        }
        // Your own words count most; then what was learned; then packs.
        add(containedFile(mineDir, "$lang.txt"), 4)
        add(containedFile(learnedDir, "$lang.txt"), 2)
        packDirectories().forEach { dir -> wordFiles(dir, lang).forEach { add(it, 1) } }
        return if (lists.isEmpty()) null else Lexicon.merge(lists)
    }

    /** The languages with any words, each with how many words each kind of list has. */
    @Synchronized
    fun summary(): Map<String, Counts> {
        val langs = sortedSetOf<String>()
        fun names(d: File): List<String> {
            PathContainment.requireContainedNoSymlinks(root, d)
            return d.listFiles()?.filter {
                PathContainment.requireNoSymlink(it)
                it.extension == "txt"
            }?.mapNotNull { runCatching { key(it.nameWithoutExtension) }.getOrNull() }.orEmpty()
        }
        val dirs = packDirectories()
        langs += names(mineDir); langs += names(learnedDir); dirs.forEach { langs += names(it) }
        return langs.associateWith { l ->
            Counts(mine(l).size, dirs.sumOf { d -> wordFiles(d, l).sumOf(::lines) }, lines(containedFile(learnedDir, "$l.txt")))
        }
    }
    data class Counts(val mine: Int, val packs: Int, val learned: Int)

    private fun lines(f: File): Int {
        PathContainment.requireNoSymlink(f)
        return if (f.isFile) f.readLines().count { it.isNotBlank() && !it.startsWith("#") } else 0
    }

    // --- Your own words ------------------------------------------------------------------------------------------------

    @Synchronized
    fun mine(languageTag: String): List<String> {
        val f = containedFile(mineDir, "${key(languageTag)}.txt")
        return if (f.isFile) f.readLines().map { it.substringBefore('\t').trim() }.filter { it.isNotEmpty() && !it.startsWith("#") } else emptyList()
    }

    /** Add words (one per line or separated by spaces/commas) to your own list; returns how many were new. */
    @Synchronized
    fun addMine(languageTag: String, text: String): Int {
        val have = mine(languageTag).toMutableList()
        val known = have.map { it.lowercase() }.toMutableSet()
        val adding = text.split('\n', '\r', ',', ';', '\t', ' ').map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") && it.lowercase() !in known }
            .distinctBy { it.lowercase() }
        if (adding.isEmpty()) return 0
        writeMine(languageTag, have + adding)
        return adding.size
    }

    @Synchronized
    fun removeMine(languageTag: String, word: String) = writeMine(languageTag, mine(languageTag).filter { !it.equals(word, ignoreCase = true) })

    private fun writeMine(languageTag: String, words: List<String>) {
        val dir = containedDir(mineDir)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Could not create the word store")
        val target = containedFile(mineDir, "${key(languageTag)}.txt")
        // Earlier words count as more used: your list's order is your priority.
        target.writeText(words.joinToString("\n", postfix = "\n"))
        cache.clear()
    }

    // --- Packs -----------------------------------------------------------------------------------------------------------

    private fun directory(pack: InstalledPack): File = directory(pack.payloadRef)
    private fun directory(ref: PackPayloadRef): File {
        if (!PackPayloads.PACK_ID.matches(ref.packId) || ref.digest?.let { !PackPayloads.DIGEST.matches(it) } == true)
            throw IOException("Invalid pack storage reference")
        val packs = containedDir(packsDir)
        val base = PathContainment.requireContainedNoSymlinks(packs, File(packs, safe(ref.packId)))
        return ref.digest?.let { PathContainment.requireContainedNoSymlinks(base, File(base, "versions/$it")) } ?: base
    }

    private fun safePackWordKey(language: String): String {
        val k = language.trim().lowercase()
        if (!SAFE_PACK_WORD_KEY.matches(k) || k.length > 64) {
            throw IOException("Invalid pack word language key: $language")
        }
        return k
    }

    private fun safeLexiconKey(kind: String): String {
        val k = kind.trim().lowercase()
        if (!SAFE_LEXICON_KEY.matches(k)) {
            throw IOException("Invalid pack lexicon key: $kind")
        }
        return k
    }

    /** Write a complete immutable version before the configuration points to it. Never overwrite undo's bytes. */
    @Synchronized
    override fun stage(pack: InstalledPack, words: Map<String, String>, lexicons: Map<String, String>) {
        if (pack.payloadDigest != PackPayloads.digest(words, lexicons)) throw IOException("Pack payload digest does not match")
        val target = directory(pack)
        if (target.isDirectory) { checkPayload(pack); return }
        val parent = target.parentFile ?: throw IOException("Invalid pack directory")
        PathContainment.requireContainedNoSymlinks(root, parent)
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Could not create the pack store")
        PathContainment.requireNoSymlink(parent)
        val staging = PathContainment.requireContainedNoSymlinks(parent, File(parent, ".tmp-${UUID.randomUUID()}"))
        if (!staging.mkdir()) throw IOException("Could not stage the pack")
        try {
            fun write(name: String, text: String) {
                val outFile = PathContainment.requireContainedNoSymlinks(staging, File(staging, name))
                FileOutputStream(outFile).use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
            }
            for ((language, text) in words) write("${safePackWordKey(language)}.txt", text)
            for ((kind, text) in lexicons) write("lexicon-${safeLexiconKey(kind)}.tsv", text)
            try { Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE) }
            catch (e: AtomicMoveNotSupportedException) { Files.move(staging.toPath(), target.toPath()) }
            checkPayload(pack)
        } finally {
            runCatching { verifyNoSymlinksInTree(staging); staging.deleteRecursively() }
        }
    }

    private fun checkPayload(pack: InstalledPack) {
        val dir = directory(pack)
        fun read(name: String): String {
            val file = PathContainment.requireContainedNoSymlinks(dir, File(dir, name))
            if (!file.isFile) throw IOException("The stored pack '${pack.name}' is missing data; open its file again")
            return file.readText()
        }
        val words = pack.wordLanguages.associateWith {
            val stem = if (pack.payloadDigest == null) safe(key(it)) else safePackWordKey(it)
            read("$stem.txt")
        }
        val lexicons = pack.lexicons.associateWith { read("lexicon-${safeLexiconKey(it)}.tsv") }
        if (pack.payloadDigest != null && pack.payloadDigest != PackPayloads.digest(words, lexicons))
            throw IOException("The stored pack '${pack.name}' is damaged; open its file again")
    }

    /** Select exactly the restored configuration's payloads; delete only versions unreachable from all history. */
    @Synchronized
    fun synchronizePacks(installed: List<InstalledPack>, retained: Set<PackPayloadRef>?) {
        installed.forEach(::checkPayload)
        selectedPacks = installed.toList(); cache.clear()
        if (retained == null) return
        val packs = containedDir(packsDir)
        val keep = retained + installed.map { it.payloadRef }
        val ids = keep.map {
            if (!PackPayloads.PACK_ID.matches(it.packId)) throw IOException("Invalid pack storage reference")
            safe(it.packId)
        }.toSet()
        packs.listFiles()?.forEach { base ->
            PathContainment.requireNoSymlink(base)
            if (!base.isDirectory) return@forEach
            PathContainment.requireContainedNoSymlinks(packs, base)
            if (base.name !in ids) {
                verifyNoSymlinksInTree(base)
                base.deleteRecursively()
            } else {
                val refs = keep.filter { safe(it.packId) == base.name }
                val digests = refs.mapNotNull { it.digest }.toSet()
                val versions = PathContainment.requireContainedNoSymlinks(base, File(base, "versions"))
                versions.listFiles()?.forEach { v ->
                    PathContainment.requireNoSymlink(v)
                    if (v.name !in digests) {
                        verifyNoSymlinksInTree(v)
                        v.deleteRecursively()
                    }
                }
                if (refs.none { it.digest == null }) {
                    base.listFiles()?.forEach { f ->
                        PathContainment.requireNoSymlink(f)
                        if (f.isFile) f.delete()
                    }
                }
            }
        }
    }

    @Synchronized
    fun installPack(packId: String, lists: Map<String, String>, lexicons: Map<String, String> = emptyMap()) {
        if (!PackPayloads.PACK_ID.matches(packId)) throw IOException("Invalid pack id")
        val packs = containedDir(packsDir)
        val dir = PathContainment.requireContainedNoSymlinks(packs, File(packs, safe(packId)))
        verifyNoSymlinksInTree(dir)
        dir.deleteRecursively()
        if (!dir.mkdirs()) throw IOException("Could not create pack directory")
        for ((lang, text) in lists) containedFile(dir, "${key(lang)}.txt").writeText(text)
        for ((kind, text) in lexicons) containedFile(dir, "lexicon-${safeLexiconKey(kind)}.tsv").writeText(text)
        cache.clear()
    }

    @Synchronized
    fun removePack(packId: String) {
        if (!PackPayloads.PACK_ID.matches(packId)) throw IOException("Invalid pack id")
        val packs = containedDir(packsDir)
        val dir = PathContainment.requireContainedNoSymlinks(packs, File(packs, safe(packId)))
        verifyNoSymlinksInTree(dir)
        dir.deleteRecursively()
        cache.clear()
    }

    /**
     * D60: the Pinyin seed together with every installed pack's Pinyin dictionary. Reads files: call it off the main
     * thread, then hand the result to the keyboard (`PinyinLexicon.installed`).
     */
    @Synchronized
    fun pinyinLexicon(): dev.mollikey.core.language.PinyinLexicon {
        val packs = packDirectories().map { containedFile(it, "lexicon-pinyin.tsv") }.filter { it.isFile }
        return packs.fold(dev.mollikey.core.language.PinyinLexicon.seed) { acc, f -> acc.plus(dev.mollikey.core.language.PinyinLexicon.parse(f.readText())) }
    }

    /** Remove the lists of every pack not in [installed]. */
    @Synchronized
    fun retainPacks(installed: Set<String>) {
        val keep = installed.map { safe(it) }.toSet()
        val packs = containedDir(packsDir)
        packs.listFiles()?.forEach {
            PathContainment.requireNoSymlink(it)
            if (it.name !in keep) {
                verifyNoSymlinksInTree(it)
                it.deleteRecursively()
                cache.clear()
            }
        }
    }

    // --- Learning (opt-in) -------------------------------------------------------------------------------------------

    /** Count one typed [word] (and the [previous] one before it). Only called when learning is on, never in private fields. */
    @Synchronized
    fun learn(languageTag: String, word: String, previous: String?) {
        val w = word.trim(); if (w.isEmpty() || w.any { it.isDigit() }) return
        val lang = key(languageTag)
        pendingWords.getOrPut(lang) { HashMap() }.merge(w, 1, Long::plus)
        if (previous != null && previous.isNotBlank() && previous.none { it.isDigit() }) pendingPairs.getOrPut(lang) { HashMap() }.merge("$previous $w", 1, Long::plus)
    }

    /** Write what was learned while typing (the keyboard went away). */
    @Synchronized
    fun flush() {
        if (pendingWords.isEmpty() && pendingPairs.isEmpty()) return
        val dir = containedDir(learnedDir)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Could not create learned word store")
        for (lang in pendingWords.keys + pendingPairs.keys) {
            val f = containedFile(learnedDir, "${key(lang)}.txt")
            val all = LinkedHashMap<String, Long>()
            if (f.isFile) f.readLines().forEach { l -> l.substringBeforeLast('\t').takeIf { it.isNotBlank() }?.let { all[it] = l.substringAfterLast('\t').toLongOrNull() ?: 1 } }
            pendingWords[lang]?.forEach { (w, n) -> all.merge(w, n, Long::plus) }
            pendingPairs[lang]?.forEach { (p, n) -> all.merge(p, n, Long::plus) }
            f.writeText(all.entries.joinToString("\n", postfix = "\n") { "${it.key}\t${it.value}" })
        }
        pendingWords.clear(); pendingPairs.clear(); cache.clear()
    }

    /** Forget everything learned, written or not. */
    @Synchronized
    fun eraseLearned() {
        pendingWords.clear(); pendingPairs.clear()
        val dir = containedDir(learnedDir)
        verifyNoSymlinksInTree(dir)
        dir.deleteRecursively()
        cache.clear()
    }

    companion object {
        private val SAFE_KEY = Regex("^(?:[a-z0-9]{1,16}(?:_[a-z0-9]{1,16})?|x-[a-z0-9]{1,32}(?:[-_][a-z0-9]{1,32})*)$")
        private val SAFE_PACK_WORD_KEY = Regex("^[a-z0-9]{1,16}(?:[-_][a-z0-9]{1,16}){0,4}$")
        private val SAFE_LEXICON_KEY = Regex("^[a-z0-9][a-z0-9_-]{0,31}$")

        fun key(languageTag: String): String {
            val raw = languageTag.trim().lowercase()
            if (raw.isEmpty() || raw.length > 64 || raw.contains('/') || raw.contains('\\') || raw.contains("..")) {
                throw IllegalArgumentException("Invalid language tag")
            }
            val k = if (raw.startsWith("x-")) raw else raw.substringBefore('-')
            if (!SAFE_KEY.matches(k) || k.length > 64) {
                throw IllegalArgumentException("Invalid language tag")
            }
            return k
        }

        private fun safe(id: String) = id.lowercase().map { if (it.isLetterOrDigit() || it == '.' || it == '-') it else '_' }.joinToString("")
    }
}
