package dev.mollikey.core.assets

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Canonical containment (`baseDir.canonicalPath + File.separator`) paired with zero-symlink
 * checks on the non-canonical [Path] segments inside [baseDir] (SEC-003).
 */
object PathContainment {
    fun requireNoSymlink(file: File) {
        if (Files.isSymbolicLink(file.toPath())) {
            throw IOException("Symbolic links are not allowed: ${file.name}")
        }
    }

    fun requireContainedNoSymlinks(baseDir: File, target: File, allowSelf: Boolean = false): File {
        requireNoSymlink(baseDir)
        val baseCanon = baseDir.canonicalFile
        val targetCanon = target.canonicalFile
        val prefix = baseCanon.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
        val isSelf = targetCanon.path == baseCanon.path
        if ((!allowSelf && isSelf) || (!isSelf && !targetCanon.path.startsWith(prefix))) {
            throw IOException("Path escapes storage root: ${target.name}")
        }
        val basePath: Path = baseDir.toPath().toAbsolutePath()
        val baseCanonPath: Path = baseCanon.toPath()
        var current: Path? = target.toPath().toAbsolutePath()
        var reachedBase = false
        while (current != null) {
            if (Files.isSymbolicLink(current)) {
                throw IOException("Symbolic links are not allowed: ${current.fileName ?: current}")
            }
            if (current == basePath || current == baseCanonPath) {
                reachedBase = true
                break
            }
            current = current.parent
        }
        if (!reachedBase) {
            throw IOException("Path escapes storage root: ${target.name}")
        }
        return targetCanon
    }
}
