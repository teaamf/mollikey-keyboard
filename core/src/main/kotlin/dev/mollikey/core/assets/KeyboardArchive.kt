package dev.mollikey.core.assets

import dev.mollikey.core.edit.KeyboardPackage
import dev.mollikey.core.edit.KeyboardPackages
import dev.mollikey.core.model.Asset
import dev.mollikey.core.model.Codec
import kotlinx.serialization.Serializable
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** One packaged file: which asset it belongs to, where it is in the archive, and its size and digest (integrity). */
@Serializable
data class ArchiveFile(val assetId: String, val path: String, val size: Long, val sha256: String)

@Serializable
data class ArchiveManifest(val format: String, val version: Int, val keyboardId: String, val files: List<ArchiveFile>)

/**
 * A self-contained keyboard (D40): `manifest.json`, `configuration.json` (the D34 package) and `assets/<file>` for every
 * MolliKey-owned file in the keyboard's dependency closure. Binaries never go inside JSON. Digests are for integrity,
 * never identity: identical bytes under different asset ids stay separate assets.
 */
object KeyboardArchive {
    const val FORMAT = "mollikey.keyboard-archive"
    const val VERSION = 1
    const val MAX_ARCHIVE_BYTES = 40L * 1024 * 1024
    const val MAX_ENTRIES = 256
    private val ASSET_ENTRY = Regex("^assets/[a-z0-9][a-z0-9._-]{0,80}$")

    sealed class Written { data class Ok(val bytes: ByteArray, val notes: List<String>) : Written(); data class Refused(val reason: String) : Written() }
    sealed class Read { data class Ok(val pkg: KeyboardPackage, val files: Map<String, ByteArray>) : Read(); data class Refused(val problems: List<String>) : Read() }

    fun isArchive(bytes: ByteArray) = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()

    /** Package [pkg] with the bytes of every owned file it uses; refused if one is missing (it wouldn't be self-contained). */
    fun write(pkg: KeyboardPackage, read: (Asset) -> ByteArray?): Written {
        val owned = pkg.workspace.assets.filter { it.path.startsWith("user/") }
        val files = mutableListOf<Pair<ArchiveFile, ByteArray>>()
        for (a in owned) {
            val bytes = read(a) ?: return Written.Refused("The file of asset '${a.name ?: a.id}' is missing on this device")
            val sha = AssetIngest.sha256(bytes)
            if (a.sha256 != null && a.sha256 != sha) return Written.Refused("The file of asset '${a.name ?: a.id}' is damaged on this device")
            files += ArchiveFile(a.id, "assets/" + a.path.removePrefix("user/"), bytes.size.toLong(), sha) to bytes
        }
        val legacy = pkg.workspace.assets.filter { !it.path.startsWith("builtin/") && !it.path.startsWith("user/") }
            .map { "Asset '${it.id}' refers to a file outside MolliKey's store (${it.path}); the file itself is not included." }
        val manifest = ArchiveManifest(FORMAT, VERSION, pkg.keyboardId, files.map { it.first })
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(name: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
            put("manifest.json", Codec.json.encodeToString(ArchiveManifest.serializer(), manifest).toByteArray(Charsets.UTF_8))
            put("configuration.json", KeyboardPackages.encode(pkg.copy(notes = legacy)).toByteArray(Charsets.UTF_8))
            files.forEach { (f, bytes) -> put(f.path, bytes) }
        }
        return Written.Ok(out.toByteArray(), legacy)
    }

    /** Read and verify everything before anything is merged or stored. */
    fun read(bytes: ByteArray): Read {
        if (bytes.size > MAX_ARCHIVE_BYTES) return Read.Refused(listOf("The package is larger than ${MAX_ARCHIVE_BYTES / 1024 / 1024} MB"))
        val entries = LinkedHashMap<String, ByteArray>()
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                var total = 0L
                var seenEntries = 0
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (++seenEntries > MAX_ENTRIES) return Read.Refused(listOf("The package has too many files"))
                    val name = e.name
                    if (e.isDirectory) continue
                    if (name != "manifest.json" && name != "configuration.json" && !ASSET_ENTRY.matches(name)) return Read.Refused(listOf("Unexpected file in the package: $name"))
                    if (name in entries) return Read.Refused(listOf("The package lists $name twice"))
                    val buf = ByteArrayOutputStream(); val chunk = ByteArray(16 * 1024)
                    while (true) {
                        val n = zip.read(chunk); if (n < 0) break
                        total += n
                        if (total > MAX_ARCHIVE_BYTES) return Read.Refused(listOf("The package expands to more than ${MAX_ARCHIVE_BYTES / 1024 / 1024} MB"))
                        buf.write(chunk, 0, n)
                    }
                    entries[name] = buf.toByteArray()
                }
            }
        } catch (e: java.io.IOException) { return Read.Refused(listOf("Not a readable package: ${e.message ?: "damaged archive"}")) }

        val manifestBytes = entries["manifest.json"] ?: return Read.Refused(listOf("The package has no manifest"))
        val configBytes = entries["configuration.json"] ?: return Read.Refused(listOf("The package has no configuration"))
        val manifest = try { Codec.json.decodeFromString(ArchiveManifest.serializer(), manifestBytes.toString(Charsets.UTF_8)) }
            catch (e: Exception) { return Read.Refused(listOf("The package manifest can't be read")) }
        if (manifest.format != FORMAT) return Read.Refused(listOf("Not a MolliKey keyboard package"))
        if (manifest.version > VERSION) return Read.Refused(listOf("Made by a newer MolliKey (archive version ${manifest.version})"))
        val (pkg, why) = KeyboardPackages.decode(configBytes.toString(Charsets.UTF_8))
        if (pkg == null) return Read.Refused(listOf(why ?: "The configuration can't be read"))
        if (pkg.keyboardId != manifest.keyboardId) return Read.Refused(listOf("The manifest and the configuration name different keyboards"))

        val problems = mutableListOf<String>()
        val files = LinkedHashMap<String, ByteArray>()
        val listed = manifest.files.map { it.path }.toSet()
        if (listed.size != manifest.files.size) problems += "The manifest lists a file twice"
        for (f in manifest.files) {
            val data = entries[f.path]
            when {
                data == null -> problems += "Missing file for asset '${f.assetId}' (${f.path})"
                data.size.toLong() != f.size || AssetIngest.sha256(data) != f.sha256 -> problems += "The file for asset '${f.assetId}' is damaged (${f.path})"
                else -> files[f.assetId] = data
            }
        }
        entries.keys.filter { it.startsWith("assets/") && it !in listed }.forEach { problems += "Unlisted file in the package: $it" }
        for (a in pkg.workspace.assets.filter { it.path.startsWith("user/") }) {
            val f = manifest.files.firstOrNull { it.assetId == a.id }
            if (f == null) problems += "Asset '${a.name ?: a.id}' has no file in the package"
            else if (a.sha256 != null && a.sha256 != f.sha256) problems += "Asset '${a.name ?: a.id}' doesn't match its packaged file"
        }
        return if (problems.isEmpty()) Read.Ok(pkg, files) else Read.Refused(problems)
    }
}
