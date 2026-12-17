package dev.mollikey.core.activation

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.CompiledBundle
import dev.mollikey.core.compile.Compiler
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

/**
 * Generation-based activation (ACT-001..003). A keyboard is either the previous verified generation or the
 * new verified one; readers never see a partial write. Also stores the editable draft workspace.
 *
 * Each generation keeps its source configuration, with its own hash, next to the compiled output (ACT-006, D30):
 * - the **source** is the durable truth, and it is never rewritten to satisfy the runtime;
 * - the **compiled output** is a deterministic derivative of source + compiler format. When it is outdated, corrupt
 *   or missing, it is rebuilt from a source that verifies and still compiles, and the rebuilt output is stored.
 * An unverifiable or no-longer-valid source is never used to fabricate a generation: loading falls back to the newest
 * older generation that works, then to the built-ins.
 */
class GenerationStore(private val root: File) {
    /** The directory this store lives in (asset files live beside it). */
    val rootDir: File get() = root
    private val gens = File(root, "generations")
    private val activeFile = File(root, "ACTIVE")
    private val draftFile = File(root, "workspace.json")
    private val draftRecovery = File(root, ".draft-recovery-pending")

    /** [recompiled]: the stored compiled output was from an older format and was rebuilt from source. */
    data class Loaded(val bundle: CompiledBundle, val generation: Int, val hash: String, val fellBack: Boolean, val recompiled: Boolean = false)

    fun activate(result: CompileResult.Ok, sourceJson: String? = null, recompile: ((String) -> CompileResult.Ok?)? = null): Int {
        gens.mkdirs()
        // With an unreadable pointer we cannot identify which legacy stages must remain unpublished.
        val previousActive = readActiveGeneration()
        val existing = listGenerations()
        val n = (existing.maxOrNull() ?: 0) + 1
        if (previousActive != null) {
            if (previousActive in existing) rememberPublication(previousActive)
            // A crash after publication can leave this marker. Before advancing ACTIVE, make that predecessor eligible.
            Files.deleteIfExists(pendingMarker(previousActive).toPath())
            // Older app versions could leave unmarked stages. Keep them ineligible even if cleanup is interrupted.
            existing.filter { it > previousActive }.forEach(::markPending)
        }
        markPending(n)
        if (sourceJson != null) {
            writeAtomically(File(gens, "$n.source.json"), sourceJson)
            writeAtomically(File(gens, "$n.source.sha256"), Compiler.sha256(sourceJson))
        }
        writeAtomically(File(gens, "$n.json"), result.json)
        writeAtomically(File(gens, "$n.sha256"), result.hash)
        // Verify what is actually on disk before switching (never trust the write call alone).
        check(verify(n) != null) { "Generation $n failed verification after writing" }
        writeAtomically(activeFile, n.toString())
        rememberPublication(n)
        pendingMarker(n).delete() // ACTIVE authorizes this generation even if marker removal fails or is interrupted.
        prune(n, keep = 2, recompile = recompile)
        return n
    }

    /**
     * Load the active generation, falling back to the newest usable older one. Null means use built-ins.
     * [recompile] rebuilds a generation whose compiled output is from an older format; it returns null if the source
     * no longer compiles.
     */
    fun loadActive(recompile: ((String) -> CompileResult.Ok?)? = null): Loaded? {
        val requested = try { readActiveGeneration() } catch (_: IOException) { return loadPublishedRecovery(recompile) }
        return loadActive(requested, recompile)
    }

    internal fun loadActive(requested: Int?, recompile: ((String) -> CompileResult.Ok?)?): Loaded? {
        if (requested != null) load(requested, recompile)?.let {
            rememberPublication(requested)
            return it.copy(fellBack = false)
        }
        for (n in recoveryGenerations(requested).sortedDescending()) {
            load(n, recompile)?.let { return it.copy(fellBack = true) }
        }
        return null
    }

    fun activeGeneration(): Int? = try { readActiveGeneration() } catch (_: IOException) { null }

    internal fun readActiveGeneration(): Int? =
        storedBytes(activeFile)?.toString(Charsets.UTF_8)?.trim()?.toIntOrNull()?.takeIf { it > 0 }

    /** An unreadable pointer cannot distinguish an unmarked legacy stage from a publication. */
    internal fun loadPublishedRecovery(recompile: ((String) -> CompileResult.Ok?)?): Loaded? {
        for (n in listGenerations().sortedDescending()) {
            if (publicationMarker(n).isFile) load(n, recompile)?.let { return it.copy(fellBack = true) }
        }
        return null
    }

    /** The verified source of the active generation, if there is one (to restart editing from what is in use). */
    fun activeSource(): String? = activeGeneration()?.let { verifiedSource(it) }
    /** Source for the generation actually loaded, which may be a recovery generation rather than ACTIVE. */
    fun sourceOf(generation: Int): String? = verifiedSource(generation)

    /** Keep external pack data for the active generation and its recovery generations too. */
    fun retainedSources(): List<String> {
        val requested = readActiveGeneration()
        val generations = generationNumbers(directoryNames(gens))
        return (listOfNotNull(requested) + recoveryGenerations(requested, generations)).map { generation ->
            // A compiled bundle does not carry the complete list of external payloads it may need.
            verifiedSource(generation) ?: throw IOException("Could not verify a retained configuration source")
        }
    }

    fun saveDraft(json: String) = writeAtomically(draftFile, json)
    /** Null means the draft is absent. An unreadable existing draft must not stand in for the built-ins. */
    fun loadDraft(): String? {
        val file = regularPath(draftFile)
        if (file != null) return Files.newBufferedReader(file, Charsets.UTF_8).use { it.readText() }
        if (attributes(File(draftRecovery, draftFile.name)) != null) throw IOException("Draft recovery has not finished")
        return null
    }

    /** Explicit recovery preserves the old path, even if its contents cannot be decoded or read. */
    internal fun replaceUnreadableDraft(json: String) {
        val pending = draftRecovery.toPath()
        val original = draftFile.toPath()
        val saved = pending.resolve("workspace.json")
        val originalExists = attributes(draftFile) != null
        if (originalExists && attributes(saved.toFile()) != null) finishDraftRecovery()
        Files.createDirectories(pending)
        val replacement = pending.resolve("replacement.json").toFile()
        writeAtomically(replacement, json)
        if (originalExists) moveAtomically(original, saved)
        try {
            moveAtomically(replacement.toPath(), original)
        } catch (error: IOException) {
            if (originalExists) runCatching { moveAtomically(saved, original) }.exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
        // The new draft is durable even if the archive directory cannot be renamed yet.
        runCatching { finishDraftRecovery() }
    }

    private fun finishDraftRecovery() {
        moveAtomically(draftRecovery.toPath(), root.toPath().resolve("recovered-draft-${UUID.randomUUID()}"))
    }

    internal fun hasPreservedDraftRecovery(): Boolean = directoryNames(root).any {
        it.startsWith("recovered-draft-")
    } || attributes(File(draftRecovery, draftFile.name)) != null

    private fun directoryNames(directory: File): List<String> = try {
        if (!directory.exists()) return emptyList()
        Files.newDirectoryStream(directory.toPath()).use { files -> files.map { it.fileName.toString() } }
    } catch (_: NoSuchFileException) {
        emptyList()
    } catch (error: DirectoryIteratorException) {
        throw error.cause ?: error
    }

    private fun storedBytes(file: File): ByteArray? = regularPath(file)?.let { Files.readAllBytes(it) }

    private fun regularPath(file: File): Path? {
        val path = file.toPath()
        val attributes = attributes(file) ?: return null
        if (!attributes.isRegularFile) throw IOException("Expected a regular configuration file")
        return path
    }

    private fun attributes(file: File): BasicFileAttributes? = try {
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) { null }

    private fun load(n: Int, recompile: ((String) -> CompileResult.Ok?)?): Loaded? {
        verify(n)?.let { (bundle, hash) -> return Loaded(bundle, n, hash, fellBack = false) }
        // The compiled derivative is unusable (outdated, corrupt or missing): rebuild it from a verified source.
        if (recompile == null) return null
        val source = verifiedSource(n) ?: return null
        val rebuilt = try { recompile(source) } catch (e: Exception) { null } ?: return null
        // Store the rebuilt derivative (the source hash first, so a crash part-way can always rebuild again).
        try {
            val sourceHash = File(gens, "$n.source.sha256")
            if (!sourceHash.isFile) writeAtomically(sourceHash, Compiler.sha256(source))
            writeAtomically(File(gens, "$n.json"), rebuilt.json)
            writeAtomically(File(gens, "$n.sha256"), rebuilt.hash)
        } catch (e: Exception) { /* read-only or full storage: the rebuilt bundle is still valid for this run */ }
        return Loaded(rebuilt.bundle, n, rebuilt.hash, fellBack = false, recompiled = true)
    }

    /**
     * The generation's source, if it can be trusted: it matches its own hash, or, for generations stored before
     * sources had hashes, the compiled output next to it is intact (and so vouches for the generation).
     * The hashes live beside the files in app-private storage: they detect accidental corruption, not tampering (D30).
     */
    private fun verifiedSource(n: Int): String? = try {
        regularPath(File(gens, "$n.source.json"))?.let { path ->
            val source = Files.newBufferedReader(path, Charsets.UTF_8).use { it.readText() }
            val hash = storedBytes(File(gens, "$n.source.sha256"))?.toString(Charsets.UTF_8)?.trim()
            source.takeIf { if (hash == null) hashMatches(n) else Compiler.sha256(it) == hash }
        }
    } catch (e: Exception) { null }

    /** Compiled output that verifies and is in the current format. */
    private fun verify(n: Int): Pair<CompiledBundle, String>? = try {
        val json = File(gens, "$n.json").readText()
        val actual = Compiler.sha256(json)
        if (actual != File(gens, "$n.sha256").readText().trim()) null
        else Compiler.decode(json).takeIf { it.format == CompiledBundle.FORMAT }?.let { it to actual }
    } catch (e: Exception) { null }

    /** The stored compiled bytes are intact (not corrupted), whatever their format. */
    private fun hashMatches(n: Int): Boolean = try {
        Compiler.sha256(File(gens, "$n.json").readText()) == File(gens, "$n.sha256").readText().trim()
    } catch (e: Exception) { false }

    /** A generation exists if either its compiled output or its source does (a missing derivative can be rebuilt). */
    private fun listGenerations(): List<Int> = generationNumbers(gens.list().orEmpty().asList())

    private fun generationNumbers(names: List<String>): List<Int> = names.mapNotNull { name ->
        when {
            name.endsWith(".source.json") -> name.removeSuffix(".source.json")
            name.endsWith(".json") -> name.removeSuffix(".json")
            name.endsWith(".published") -> name.removeSuffix(".published")
            else -> null
        }?.toIntOrNull()
    }.distinct()

    private fun pendingMarker(n: Int) = File(gens, "$n.pending")
    private fun publicationMarker(n: Int) = File(gens, "$n.published")

    private fun rememberPublication(n: Int) {
        val marker = publicationMarker(n)
        if (!marker.isFile) runCatching { writeAtomically(marker, "") }
    }

    private fun markPending(n: Int) {
        val marker = pendingMarker(n)
        if (!marker.exists()) writeAtomically(marker, "")
    }

    private fun recoveryGenerations(active: Int?, generations: List<Int> = listGenerations()): List<Int> = generations.filter {
        (active == null || it < active) && !pendingMarker(it).exists()
    }

    private fun prune(active: Int, keep: Int, recompile: ((String) -> CompileResult.Ok?)?) {
        // A verified source can recover an older generation even if its derivative cannot be cached yet.
        val verified = setOf(active) + recoveryGenerations(active).sortedDescending().asSequence()
            .filter { load(it, recompile) != null }.take(keep - 1).toSet()
        for (n in listGenerations()) if (n < active && n !in verified) {
            val files = listOf("json", "sha256", "source.json", "source.sha256", "published").map { File(gens, "$n.$it") }
            files.forEach { it.delete() }
            if (files.none { it.exists() }) pendingMarker(n).delete()
        }
    }

    private fun writeAtomically(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, ".${target.name}.tmp")
        FileOutputStream(tmp).use { out -> out.write(content.toByteArray(Charsets.UTF_8)); out.fd.sync() }
        moveAtomically(tmp.toPath(), target.toPath())
    }

    private fun moveAtomically(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
