package dev.mollikey.core

import dev.mollikey.core.model.Trigger
import dev.mollikey.core.runtime.EditorPort
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.language.Graphemes
import org.junit.Assert.*
import org.junit.Test

class GraphemeWindowTest {
    private fun delete(editor: EditorPort, platform: FakePlatform = FakePlatform()): Boolean {
        val session = KeyboardSession(Fixtures.bundle, "english", editor, platform)
        return session.trigger(session.activeGroup.keys.single { it.buttonId == "delete" }, Trigger.TAP)
    }

    @Test fun longCharactersAreDeletedWholeWithOnlyTheNecessaryContextGrowth() {
        val cases = listOf(
            "🇦".repeat(17) to "🇦".repeat(16),
            "a" + "\u0308".repeat(40) to "",
            "👩" + "\u0308".repeat(40) + "\u200D💻" to "",
            "\u0915\u094D" + "\u0308".repeat(40) + "\u0937" to "",
        )
        for ((before, after) in cases) {
            val base = FakeEditor().apply { committed.append(before) }
            val requests = mutableListOf<Int>()
            val editor = object : EditorPort by base {
                override fun textBeforeCursor(maxChars: Int) = base.textBeforeCursor(maxChars).also { requests += maxChars }
            }
            assertTrue(delete(editor))
            assertEquals("Only the final whole cluster is removed (input ${before.length} units)", after, base.visible)
            assertEquals(listOf(32, 64), requests)
        }
    }

    @Test fun ordinaryLongTextKeepsTheOriginalSmallRead() {
        val base = FakeEditor().apply { committed.append("a".repeat(100)) }
        val requests = mutableListOf<Int>()
        val editor = object : EditorPort by base {
            override fun textBeforeCursor(maxChars: Int) = base.textBeforeCursor(maxChars).also { requests += maxChars }
        }
        assertTrue(delete(editor))
        assertEquals("a".repeat(99), base.visible)
        assertEquals(listOf(32), requests)
    }

    @Test fun anUnprovenClusterAtTheHardCapIsLeftIntact() {
        val value = "a" + "\u0308".repeat(5000)
        val base = FakeEditor().apply { committed.append(value) }
        val requests = mutableListOf<Int>(); val platform = FakePlatform()
        val editor = object : EditorPort by base {
            override fun textBeforeCursor(maxChars: Int) = base.textBeforeCursor(maxChars).also { requests += maxChars }
        }
        delete(editor, platform)
        assertEquals(value, base.visible)
        assertEquals(listOf(32, 64, 128, 256, 512, 1024, 2048, 4096), requests)
        assertTrue(platform.notices.isNotEmpty())
    }

    @Test fun aHostThatSuppliesOnlyAShortPartialWindowIsNotTreatedAsComplete() {
        val value = "a" + "\u0308".repeat(40)
        val base = FakeEditor().apply { committed.append(value) }; val platform = FakePlatform()
        val requests = mutableListOf<Int>()
        val editor = object : EditorPort by base {
            override fun textBeforeCursor(maxChars: Int) = base.textBeforeCursor(16).also { requests += maxChars }
            override fun precedingReadContainsFieldStart() = false
        }
        delete(editor, platform)
        assertEquals(value, base.visible)
        assertEquals(listOf(32, 64), requests)
        assertTrue(platform.notices.isNotEmpty())
    }

    @Test fun inconsistentOrChangedContextCannotDeleteFromTheEditor() {
        for (staleMetadata in listOf(false, true)) {
            val base = FakeEditor().apply { committed.append("a" + "\u0308".repeat(40)) }
            var reads = 0; val platform = FakePlatform()
            val editor = object : EditorPort by base {
                override fun textBeforeCursor(maxChars: Int): String {
                    reads++
                    if (!staleMetadata && reads == 2) { base.committed.clear(); base.committed.append("Changed field") }
                    return base.textBeforeCursor(maxChars)
                }
                override fun precedingReadIsCurrent() = !staleMetadata
            }
            val original = base.visible
            delete(editor, platform)
            assertEquals(if (staleMetadata) original else "Changed field", base.visible)
            assertTrue(platform.notices.isNotEmpty())
        }
    }

    @Test fun selectingAnOversizedCharacterDeletesWithoutReadingItsText() {
        val base = FakeEditor().apply { committed.append("a" + "\u0308".repeat(5000)); selection = 0 until committed.length }
        assertTrue(delete(base))
        assertEquals("", base.visible)
        assertEquals(0, base.beforeReads)
    }

    @Test fun anyBoundaryDeclaredKnownAgreesWithTheCompleteContext() {
        val prefixes = listOf("a".repeat(40), "🇦".repeat(17), "👩" + "\u0308".repeat(40) + "\u200D",
            "\u0915\u094D" + "\u0308".repeat(40), "\u0600".repeat(40))
        var known = 0; var unknown = 0
        javaClass.getResourceAsStream("/unicode/17.0.0/GraphemeBreakTest.txt")!!.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.filter { it.substringBefore('#').isNotBlank() }.forEach { raw ->
                val sample = StringBuilder()
                raw.substringBefore('#').trim().split(Regex("\\s+")).filter { it != "÷" && it != "×" }
                    .forEach { sample.appendCodePoint(it.toInt(16)) }
                for (prefix in prefixes) {
                    val full = prefix + sample
                    val value = Graphemes.lastClusterLengthInWindow(full.takeLast(32), complete = false)
                    if (value == null) unknown++ else {
                        known++
                        assertEquals("A known suffix boundary must not depend on the omitted prefix", Graphemes.lastClusterLength(full), value)
                    }
                }
            }
        }
        assertTrue(known > 0); assertTrue(unknown > 0)
    }
}
