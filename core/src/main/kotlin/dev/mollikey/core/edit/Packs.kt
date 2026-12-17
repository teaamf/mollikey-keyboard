package dev.mollikey.core.edit

import dev.mollikey.core.assets.AssetIngest
import dev.mollikey.core.model.*
import kotlinx.serialization.Serializable
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * D55: a pack is data for the app's skeleton: keyboards, languages (their rules included), word lists, pictures and
 * sounds, in one file. MolliKey has no internet access: a pack is a file the person opens with MolliKey (downloaded
 * with their browser from a pack site such as a GitHub repository, or handed over by another app). Installed, it is
 * read-only (unlike the built-ins, D57); a newer version of the same pack replaces it; removing it keeps what the person's own
 * things still use.
 *
 * File: a zip with `pack.json` ([PackManifest]), `configuration.json` (a workspace of the pack's objects),
 * `words/<language>.txt` (word lists, see Lexicon.parse), `assets/<file>` (pictures and sounds) and, D60,
 * `lexicons/<kind>.tsv` (an input method's dictionary: for `pinyin`, "toneless pinyin<TAB>word<TAB>weight" lines).
 */
@Serializable
data class PackManifest(
    val format: String,
    val version: Int,
    /** Stable across versions, e.g. "org.mollikey.lang.fr". */
    val id: String,
    val name: String,
    val packVersion: Int,
    val description: String? = null,
    /** Required: a pack without a licence can't be installed (D49: permissive licences only, said plainly). */
    val licence: String,
    /** Who made the data, shown wherever the pack is (CC BY needs it). */
    val attribution: String? = null,
    val words: List<PackFile> = emptyList(),
    val assets: List<PackFile> = emptyList(),
    /** D60: input method dictionaries ([PackFile.key]: the kind, one of [PackArchive.LEXICON_KINDS]). */
    val lexicons: List<PackFile> = emptyList(),
) {
    companion object { const val FORMAT = "mollikey.pack"; const val VERSION = 1 }
}

/** A file in the pack: what it is for ([key]: a language for words, an asset id for assets), its path, size and digest. */
@Serializable
data class PackFile(val key: String, val path: String, val size: Long, val sha256: String)

data class PackContents(val manifest: PackManifest, val workspace: Workspace, val words: Map<String, String>, val assets: Map<String, ByteArray>,
                        val lexicons: Map<String, String> = emptyMap())

object PackArchive {
    const val MAX_BYTES = 96L * 1024 * 1024
    private const val MAX_ENTRIES = 512
    private val ENTRY = Regex("^(words|assets|lexicons)/[A-Za-z0-9][A-Za-z0-9._-]{0,80}$")
    /** D60: the input methods a pack can bring a dictionary for. */
    val LEXICON_KINDS = setOf("pinyin")

    sealed class Read { data class Ok(val pack: PackContents) : Read(); data class Refused(val problems: List<String>) : Read() }

    fun isPack(bytes: ByteArray) = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() && entryNames(bytes).contains("pack.json")

    /**
     * The file names a zip lists, from its central directory (the table at its end), without decompressing anything:
     * telling whether a file is a pack must cost nothing even for a hostile file (a "zip bomb" would otherwise be
     * inflated entry by entry just to be skipped). [read] then checks everything, with its size limits.
     */
    private fun entryNames(bytes: ByteArray): Set<String> = runCatching {
        fun u16(i: Int) = (bytes[i].toInt() and 0xFF) or ((bytes[i + 1].toInt() and 0xFF) shl 8)
        fun u32(i: Int) = u16(i).toLong() or (u16(i + 2).toLong() shl 16)
        // End of central directory: 22 bytes plus a comment of up to 64 KB, at the very end.
        val eocd = (bytes.size - 22 downTo maxOf(0, bytes.size - 22 - 65535)).firstOrNull { i -> u32(i) == 0x06054b50L } ?: return@runCatching emptySet()
        val count = u16(eocd + 10); var at = u32(eocd + 16).toInt()
        val names = HashSet<String>()
        repeat(minOf(count, MAX_ENTRIES + 1)) {
            if (at < 0 || at + 46 > bytes.size || u32(at) != 0x02014b50L) return@runCatching names
            val nameLen = u16(at + 28); val extra = u16(at + 30); val comment = u16(at + 32)
            if (at + 46 + nameLen > bytes.size) return@runCatching names
            names += String(bytes, at + 46, nameLen, Charsets.UTF_8)
            at += 46 + nameLen + extra + comment
        }
        names
    }.getOrDefault(emptySet())

    /** Build a pack file (for pack makers and tests). Digests and sizes are filled in here. */
    fun write(id: String, name: String, packVersion: Int, licence: String, attribution: String?, workspace: Workspace,
              words: Map<String, String> = emptyMap(), assets: Map<String, Pair<String, ByteArray>> = emptyMap(), description: String? = null,
              lexicons: Map<String, String> = emptyMap()): ByteArray {
        val wordFiles = words.map { (lang, text) -> val b = text.toByteArray(Charsets.UTF_8); PackFile(lang, "words/$lang.txt", b.size.toLong(), AssetIngest.sha256(b)) to b }
        val assetFiles = assets.map { (assetId, f) -> PackFile(assetId, "assets/${f.first}", f.second.size.toLong(), AssetIngest.sha256(f.second)) to f.second }
        val lexiconFiles = lexicons.map { (kind, text) -> val b = text.toByteArray(Charsets.UTF_8); PackFile(kind, "lexicons/$kind.tsv", b.size.toLong(), AssetIngest.sha256(b)) to b }
        val manifest = PackManifest(PackManifest.FORMAT, PackManifest.VERSION, id, name, packVersion, description, licence, attribution,
            wordFiles.map { it.first }, assetFiles.map { it.first }, lexiconFiles.map { it.first })
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(n: String, b: ByteArray) { zip.putNextEntry(ZipEntry(n)); zip.write(b); zip.closeEntry() }
            put("pack.json", Codec.json.encodeToString(PackManifest.serializer(), manifest).toByteArray(Charsets.UTF_8))
            put("configuration.json", Codec.encode(workspace).toByteArray(Charsets.UTF_8))
            (wordFiles + assetFiles + lexiconFiles).forEach { (f, b) -> put(f.path, b) }
        }
        return out.toByteArray()
    }

    /** Read and check everything before anything is installed. */
    fun read(bytes: ByteArray): Read {
        if (bytes.size > MAX_BYTES) return Read.Refused(listOf("The pack is larger than ${MAX_BYTES / 1024 / 1024} MB"))
        val entries = LinkedHashMap<String, ByteArray>()
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                var total = 0L
                var seenEntries = 0
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (++seenEntries > MAX_ENTRIES) return Read.Refused(listOf("The pack has too many files"))
                    if (e.isDirectory) continue
                    val n = e.name
                    if (n != "pack.json" && n != "configuration.json" && !ENTRY.matches(n)) return Read.Refused(listOf("Unexpected file in the pack: $n"))
                    if (n in entries) return Read.Refused(listOf("The pack lists $n twice"))
                    val buf = ByteArrayOutputStream(); val chunk = ByteArray(32 * 1024)
                    while (true) { val r = zip.read(chunk); if (r < 0) break; total += r; if (total > MAX_BYTES) return Read.Refused(listOf("The pack expands to more than ${MAX_BYTES / 1024 / 1024} MB")); buf.write(chunk, 0, r) }
                    entries[n] = buf.toByteArray()
                }
            }
        } catch (e: java.io.IOException) { return Read.Refused(listOf("Not a readable pack: ${e.message ?: "damaged file"}")) }
        val m = try { Codec.json.decodeFromString(PackManifest.serializer(), (entries["pack.json"] ?: return Read.Refused(listOf("Not a MolliKey pack (no pack.json)"))).toString(Charsets.UTF_8)) }
            catch (e: Exception) { return Read.Refused(listOf("The pack's description (pack.json) can't be read")) }
        if (m.format != PackManifest.FORMAT) return Read.Refused(listOf("Not a MolliKey pack"))
        if (m.version > PackManifest.VERSION) return Read.Refused(listOf("Made for a newer MolliKey (pack format ${m.version})"))
        val problems = mutableListOf<String>()
        if (!Regex("^[a-z0-9][a-z0-9._-]{1,80}$").matches(m.id)) problems += "The pack's id '${TextSanitizer.stripControlAndBidi(m.id)}' isn't valid (lower-case letters, digits, dots and dashes)"
        if (m.licence.isBlank()) problems += "The pack doesn't say its licence"
        else if (!isValidSpdxLicence(m.licence)) problems += "The pack's licence '${TextSanitizer.stripControlAndBidi(m.licence)}' isn't a valid SPDX licence expression"
        val ws = when (val d = Codec.decode((entries["configuration.json"] ?: "{}".toByteArray()).toString(Charsets.UTF_8))) {
            is Codec.Result.Ok -> d.workspace
            is Codec.Result.Failure -> { problems += "The pack's configuration can't be read: ${d.message}"; Workspace() }
        }
        fun take(f: PackFile): ByteArray? = entries[f.path]?.takeIf { it.size.toLong() == f.size && AssetIngest.sha256(it) == f.sha256 }
            ?: null.also { problems += "The pack's file ${f.path} is missing or damaged" }
        val words = m.words.mapNotNull { f ->
            if (!WORD_KEY.matches(f.key.lowercase())) {
                problems += "The pack's word list key '${TextSanitizer.stripControlAndBidi(f.key)}' isn't valid"
                null
            } else take(f)?.let { f.key to it.toString(Charsets.UTF_8) }
        }.toMap()
        val assets = m.assets.mapNotNull { f -> take(f)?.let { f.key to it } }.toMap()
        val lexicons = m.lexicons.mapNotNull { f ->
            if (f.key !in LEXICON_KINDS) { problems += "The pack's dictionary '${f.key}' is for an input method MolliKey doesn't have"; return@mapNotNull null }
            val text = take(f)?.toString(Charsets.UTF_8) ?: return@mapNotNull null
            if (dev.mollikey.core.language.PinyinLexicon.parse(text).size == 0) { problems += "The pack's ${f.key} dictionary has no entries"; null } else f.key to text
        }.toMap()
        val listed = (m.words + m.assets + m.lexicons).map { it.path }.toSet()
        entries.keys.filter { it != "pack.json" && it != "configuration.json" && it !in listed }.forEach { problems += "Unlisted file in the pack: $it" }
        for (a in ws.assets) if (a.path.startsWith("user/") && a.id !in assets) problems += "The pack's picture or sound '${a.name ?: a.id}' has no file"
        return if (problems.isEmpty()) Read.Ok(PackContents(m, ws, words, assets, lexicons)) else Read.Refused(problems)
    }

    private val WORD_KEY = Regex("^[a-z0-9]{1,16}(?:[-_][a-z0-9]{1,16}){0,4}$")
    private val SPDX_SIMPLE_ID = Regex("^[A-Za-z0-9][A-Za-z0-9.-]{0,63}\\+?$")
    private val SPDX_LICENSE_REF = Regex("^(?:DocumentRef-[A-Za-z0-9.-]{1,64}:)?LicenseRef-[A-Za-z0-9.-]{1,64}$")
    private val RESERVED_NON_LICENCE = setOf("NONE", "NOASSERTION", "UNKNOWN", "UNSPECIFIED", "PROPRIETARY", "UNLICENSED")

    /**
     * Validate SPDX licence expressions (allowing single-token IDs like "CC0" as well as standard
     * compound expressions with AND / OR / WITH and parentheses), while rejecting blanks,
     * control/bidi characters, and arbitrary prose.
     */
    fun isValidSpdxLicence(raw: String): Boolean {
        if (raw.isBlank() || raw.length > 256) return false
        for (ch in raw) {
            if (TextSanitizer.isControlOrBidi(ch) || ch.code !in 0x20..0x7E) return false
        }
        val trimmed = raw.trim()
        val tokens = ArrayList<String>()
        var i = 0
        while (i < trimmed.length) {
            val c = trimmed[i]
            when {
                c == ' ' -> i++
                c == '(' || c == ')' -> { tokens += c.toString(); i++ }
                else -> {
                    val start = i
                    while (i < trimmed.length && trimmed[i] != ' ' && trimmed[i] != '(' && trimmed[i] != ')') i++
                    tokens += trimmed.substring(start, i)
                }
            }
        }
        if (tokens.isEmpty()) return false
        var pos = 0
        fun isId(tok: String): Boolean {
            if (tok == "AND" || tok == "OR" || tok == "WITH" || tok == "(" || tok == ")") return false
            if (tok.uppercase() in RESERVED_NON_LICENCE) return false
            if (tok.endsWith(".") || tok.startsWith(".") || tok.contains("..")) return false
            return SPDX_LICENSE_REF.matches(tok) || SPDX_SIMPLE_ID.matches(tok)
        }
        val parser = object {
            fun expr(): Boolean {
                if (!term()) return false
                while (pos < tokens.size && (tokens[pos] == "AND" || tokens[pos] == "OR")) {
                    pos++
                    if (!term()) return false
                }
                return true
            }
            fun term(): Boolean {
                if (pos >= tokens.size) return false
                if (tokens[pos] == "(") {
                    pos++
                    if (!expr()) return false
                    if (pos >= tokens.size || tokens[pos] != ")") return false
                    pos++
                    return true
                }
                val id = tokens[pos]
                if (!isId(id)) return false
                pos++
                if (pos < tokens.size && tokens[pos] == "WITH") {
                    pos++
                    if (pos >= tokens.size) return false
                    val exc = tokens[pos]
                    if (!isId(exc) || exc.endsWith("+")) return false
                    pos++
                }
                return true
            }
        }
        return parser.expr() && pos == tokens.size
    }
}

object Packs {
    data class Installed(val workspace: Workspace, val renamed: Map<String, String>, val notes: List<String>)

    /** Every object installed packs own: read-only in the editor (D55). */
    fun owned(ws: Workspace): Set<ObjectRef> = ws.packs.flatMap { p -> p.objects.mapNotNull { parse(it) } }.toSet()

    /**
     * Install [pack] into [ws]: its objects are added under their own ids (renamed only where one of the person's
     * objects already has that id). A newer or same version of an installed pack replaces it.
     */
    fun install(ws: Workspace, pack: PackContents): Installed {
        val m = pack.manifest
        val safeName = TextSanitizer.stripControlAndBidi(m.name).ifBlank { m.id }
        val safeAttribution = m.attribution?.let(TextSanitizer::stripControlAndBidi)?.takeIf { it.isNotBlank() }
        val safeDescription = m.description?.let(TextSanitizer::stripControlAndBidi)?.takeIf { it.isNotBlank() }
        val previous = ws.packs.firstOrNull { it.id == m.id }
        val notes = mutableListOf<String>()
        if (previous != null && previous.version > m.packVersion)
            throw Refusal("A newer version of “$safeName” is installed (${previous.version}); this file is version ${m.packVersion}")
        val base = if (previous != null) without(ws, previous.objects.mapNotNull { parse(it) }.toSet()).copy(packs = ws.packs.filter { it.id != m.id }) else ws
        // Ids the person (or another pack, or a built-in) already uses: the pack's object is renamed, never theirs.
        val taken = References.objects(base).map { it.first }.toSet()
        val renamed = HashMap<String, String>()
        val incoming = References.objects(pack.workspace).map { it.first }
        val newIds = HashMap<ObjectRef, String>()
        val used = taken.map { it.kind to it.id }.toMutableSet()
        for (r in incoming) if (r in taken) {
            val id = generateSequence(2) { it + 1 }.map { "${r.id}-$it" }.first { (r.kind to it) !in used }
            used += r.kind to id; newIds[r] = id; renamed[r.id] = id
        }
        val fragment = if (newIds.isEmpty()) pack.workspace else References.rewrite(pack.workspace, { kind, id -> newIds[ObjectRef(kind, id)] ?: id })
        val record = InstalledPack(m.id, safeName, m.packVersion, m.licence, safeAttribution, safeDescription,
            References.objects(fragment).map { "${it.first.kind}:${it.first.id}" }, m.words.map { it.key }, m.lexicons.map { it.key },
            dev.mollikey.core.assets.PackPayloads.digest(pack.words, pack.lexicons))
        if (renamed.isNotEmpty()) notes += "Some of the pack's parts were renamed, because yours have the same names: ${renamed.entries.take(5).joinToString { "${it.key} → ${it.value}" }}"
        return Installed(plus(base, fragment).copy(packs = base.packs + record), renamed, notes)
    }

    /**
     * Remove pack [packId]: its objects go, except those the person's own objects still use, which become theirs
     * (no longer read-only). Returns the workspace and what was kept.
     */
    fun remove(ws: Workspace, packId: String): Pair<Workspace, List<ObjectRef>> {
        val p = ws.packs.firstOrNull { it.id == packId } ?: throw Refusal("No pack '$packId' is installed")
        val mine = p.objects.mapNotNull { parse(it) }.toSet()
        val rest = without(ws, mine)
        // Kept: what anything outside the pack still reaches.
        val keep = HashSet<ObjectRef>()
        var frontier = (References.referencesOf(rest.app) + References.objects(rest).flatMap { (_, o) -> References.referencesOf(o) }).filter { it in mine }
        val all = References.objects(ws).toMap()
        while (frontier.isNotEmpty()) {
            val next = ArrayList<ObjectRef>()
            for (r in frontier) if (keep.add(r)) all[r]?.let { o -> next += References.referencesOf(o).filter { it in mine } }
            frontier = next
        }
        return without(ws, mine - keep).copy(packs = ws.packs.filter { it.id != packId }) to keep.toList()
    }

    private fun parse(s: String): ObjectRef? = s.indexOf(':').takeIf { it > 0 }?.let { i -> runCatching { ObjectRef(Kind.valueOf(s.substring(0, i)), s.substring(i + 1)) }.getOrNull() }

    private fun without(ws: Workspace, refs: Set<ObjectRef>): Workspace {
        fun ok(k: Kind, id: String) = ObjectRef(k, id) !in refs
        return ws.copy(
            keyboards = ws.keyboards.filter { ok(Kind.KEYBOARD, it.id) }, groups = ws.groups.filter { ok(Kind.GROUP, it.id) },
            groupVariants = ws.groupVariants.filter { ok(Kind.GROUP, it.id) }, layouts = ws.layouts.filter { ok(Kind.LAYOUT, it.id) },
            buttons = ws.buttons.filter { ok(Kind.BUTTON, it.id) }, effects = ws.effects.filter { ok(Kind.EFFECT, it.id) },
            states = ws.states.filter { ok(Kind.STATE, it.id) }, assets = ws.assets.filter { ok(Kind.ASSET, it.id) },
            feedbackProfiles = ws.feedbackProfiles.filter { ok(Kind.FEEDBACK_PROFILE, it.id) }, styleProfiles = ws.styleProfiles.filter { ok(Kind.STYLE_PROFILE, it.id) },
            themes = ws.themes.filter { ok(Kind.THEME, it.id) }, payloads = ws.payloads.filter { ok(Kind.PAYLOAD, it.id) },
            deliveryPolicies = ws.deliveryPolicies.filter { ok(Kind.DELIVERY_POLICY, it.id) },
            languageProfiles = ws.languageProfiles.filter { ok(Kind.LANGUAGE_PROFILE, it.id) }, writingSystems = ws.writingSystems.filter { ok(Kind.WRITING_SYSTEM, it.id) },
        )
    }

    private fun plus(a: Workspace, b: Workspace) = a.copy(
        keyboards = a.keyboards + b.keyboards, groups = a.groups + b.groups, groupVariants = a.groupVariants + b.groupVariants,
        layouts = a.layouts + b.layouts, buttons = a.buttons + b.buttons, effects = a.effects + b.effects, states = a.states + b.states,
        assets = a.assets + b.assets, feedbackProfiles = a.feedbackProfiles + b.feedbackProfiles, styleProfiles = a.styleProfiles + b.styleProfiles,
        themes = a.themes + b.themes, payloads = a.payloads + b.payloads, deliveryPolicies = a.deliveryPolicies + b.deliveryPolicies,
        languageProfiles = a.languageProfiles + b.languageProfiles, writingSystems = a.writingSystems + b.writingSystems,
    )
}
