package dev.mollikey.core

import dev.mollikey.core.edit.PackArchive
import dev.mollikey.core.model.Workspace
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Packs come from the internet (D55, D58): a hostile file must be refused with a reason, never crash, never expand
 * without limit, and never be decompressed just to tell whether it is a pack.
 */
class PackSafetyTest {
    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return out.toByteArray()
    }
    private fun real() = PackArchive.write("demo.pack", "Demo", 1, "CC0", null, Workspace())
    private fun refused(bytes: ByteArray) = (PackArchive.read(bytes) as? PackArchive.Read.Refused ?: error("expected a refusal")).problems.joinToString()

    @Test fun aPackIsRecognisedAndOtherFilesAreNot() {
        assertTrue(PackArchive.isPack(real()))
        assertTrue(PackArchive.read(real()) is PackArchive.Read.Ok)
        assertFalse("JSON", PackArchive.isPack("{\"keyboards\":[]}".toByteArray()))
        assertFalse("a zip that isn't a pack", PackArchive.isPack(zip("notes.txt" to "hello".toByteArray())))
        assertFalse("empty", PackArchive.isPack(ByteArray(0)))
    }

    /** 120 MB of zeros compresses to a few hundred KB: recognised from the directory, refused by the size limit. */
    @Test fun aZipBombIsRefusedByItsExpandedSize() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("assets/big.bin")); val zeros = ByteArray(1 shl 20); repeat(120) { z.write(zeros) }; z.closeEntry()
            z.putNextEntry(ZipEntry("pack.json")); z.write("{}".toByteArray()); z.closeEntry()
        }
        val bomb = out.toByteArray()
        assertTrue("small on disk: ${bomb.size}", bomb.size < 2 * 1024 * 1024)
        assertTrue("recognised from its directory", PackArchive.isPack(bomb))
        assertTrue(refused(bomb).contains("expands to more than"))
        // Without decompressing: break the compressed bytes but keep the directory; telling it is a pack still works,
        // which it couldn't if the entries were inflated to be skipped (a timing check was flaky on a busy machine).
        val broken = bomb.copyOf().also { b -> for (i in 200 until 40_000) b[i] = 0x7F }
        assertTrue("found without inflating anything", PackArchive.isPack(broken))
    }

    @Test fun damagedTraversingOrTruncatedFilesAreRefusedWithoutCrashing() {
        val good = real()
        assertTrue(refused(zip("pack.json" to "{}".toByteArray(), "../evil.txt" to "x".toByteArray())).contains("Unexpected file"))
        assertTrue(refused(zip("pack.json" to "{}".toByteArray(), "words/../../x" to "x".toByteArray())).contains("Unexpected file"))
        val truncated = good.copyOf(good.size / 2)
        assertFalse(PackArchive.isPack(truncated))
        PackArchive.read(truncated).let { assertTrue("$it", it is PackArchive.Read.Refused) }
        // Damage the compressed bytes in the middle: the directory still names pack.json; reading refuses with a reason.
        val damaged = good.copyOf().also { b -> for (i in 40 until minOf(200, b.size / 2)) b[i] = 0x55 }
        PackArchive.read(damaged).let { assertTrue("$it", it is PackArchive.Read.Refused) }
    }
}

/** Keyboard files come from anywhere too: deeply nested JSON must be refused, not crash the reader. */
class ImportSafetyTest {
    @Test fun deeplyNestedJsonIsRefusedNotACrash() {
        val deep = "[".repeat(100_000) + "]".repeat(100_000)
        for (text in listOf(deep,
            """{"schemaVersion":2,"effects":[{"type":"CommitText","id":"e","text":$deep}]}""",
            """{"schemaVersion":2,"keyboards":$deep}""")) {
            val r = try { dev.mollikey.core.model.Codec.decode(text) } catch (e: StackOverflowError) { fail("crashed: stack overflow"); return }
            assertTrue("refused: $r".take(120), r is dev.mollikey.core.model.Codec.Result.Failure)
        }
    }
}
