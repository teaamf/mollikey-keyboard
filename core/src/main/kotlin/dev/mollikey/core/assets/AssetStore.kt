package dev.mollikey.core.assets

import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * MolliKey-owned storage for user asset files (D40). Assets refer to paths in here ("user/<random>.<ext>"), never to
 * where a file came from (a picker URI can lose its permission, move or vanish). Files are written once and never
 * modified: replacing a shared asset's file writes a new file.
 */
interface AssetStore {
    fun read(path: String): ByteArray?
    fun write(path: String, bytes: ByteArray)
    fun delete(path: String)
    fun exists(path: String): Boolean

    companion object {
        /** A fresh owned path for content with [extension]. */
        fun newPath(extension: String) = "user/" + UUID.randomUUID().toString().replace("-", "").take(20) + "." + extension
        val USER_PATH = Regex("^user/[a-z0-9]{1,40}\\.[a-z0-9]{1,5}$")
    }
}

/** Files under [dir], with the owned-path rule enforced on every access (SEC-003). */
class DirectoryAssetStore(private val dir: File) : AssetStore {
    private fun file(path: String): File {
        if (!AssetStore.USER_PATH.matches(path)) throw IOException("Not an owned asset path: $path")
        return PathContainment.requireContainedNoSymlinks(dir, File(dir, path))
    }
    override fun read(path: String): ByteArray? = try {
        file(path).takeIf { it.isFile }?.readBytes()
    } catch (_: IOException) { null }
    override fun write(path: String, bytes: ByteArray) {
        val f = file(path)
        val parent = f.parentFile ?: throw IOException("Missing asset directory")
        PathContainment.requireContainedNoSymlinks(dir, parent)
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Could not create asset directory")
        PathContainment.requireNoSymlink(dir)
        PathContainment.requireNoSymlink(parent)
        val tmp = PathContainment.requireContainedNoSymlinks(dir, File(parent, f.name + ".tmp"))
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) { tmp.delete(); throw IOException("Could not store $path") }
    }
    override fun delete(path: String) { runCatching { file(path).delete() } }
    override fun exists(path: String) = runCatching { file(path).isFile }.getOrDefault(false)
}
