package dev.mollikey.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mollikey.core.language.Graphemes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** External golden boundaries on Android's actual runtime, independent of its Unicode database. */
@RunWith(AndroidJUnit4::class)
class GraphemeCompatibilityTest {
    @Test fun unknownCursorBoundsCannotMakeAShortPartialReplyComplete() {
        val connection = object : android.view.inputmethod.InputConnectionWrapper(null, false) {
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = "\u0308".repeat(16)
            override fun getSelectedText(flags: Int): CharSequence = error("Selected text must never be requested")
        }
        val editor = dev.mollikey.app.ime.AndroidEditor({ connection }, { null }, { -1 to -1 })
        assertEquals(16, editor.textBeforeCursor(32).length)
        assertTrue(editor.precedingReadIsCurrent())
        assertEquals(false, editor.precedingReadContainsFieldStart())
    }

    @Test fun editorReadMetadataDistinguishesTruncationAndAReplacedConnection() {
        val requests = mutableListOf<Int>()
        var range = 100 to 100
        var connection: android.view.inputmethod.InputConnection = object : android.view.inputmethod.InputConnectionWrapper(null, false) {
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence {
                requests += n; return "a".repeat(minOf(n, 100))
            }
            override fun getSelectedText(flags: Int): CharSequence = error("Selected text must never be requested")
        }
        val editor = dev.mollikey.app.ime.AndroidEditor({ connection }, { android.view.inputmethod.EditorInfo() }, { range })
        assertEquals(32, editor.textBeforeCursor(32).length)
        assertTrue(editor.precedingReadIsCurrent()); assertEquals(false, editor.precedingReadContainsFieldStart())
        assertEquals(100, editor.textBeforeCursor(128).length)
        assertTrue(editor.precedingReadIsCurrent()); assertEquals(true, editor.precedingReadContainsFieldStart())
        assertEquals(listOf(32, 128), requests)
        connection = android.view.inputmethod.InputConnectionWrapper(null, false)
        assertFalse(editor.precedingReadIsCurrent())
    }

    @Test fun selectionChangesDuringAReadInvalidateItsMetadata() {
        var range = 10 to 10
        val connection = object : android.view.inputmethod.InputConnectionWrapper(null, false) {
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence {
                range = 11 to 11; return "fixture"
            }
            override fun getSelectedText(flags: Int): CharSequence = error("Selected text must never be requested")
        }
        val editor = dev.mollikey.app.ime.AndroidEditor({ connection }, { android.view.inputmethod.EditorInfo() }, { range })
        editor.textBeforeCursor(32)
        assertFalse(editor.precedingReadIsCurrent())
    }

    @Test fun pinnedBoundariesMatchOnThisAndroidRuntime() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        var cases = 0
        var checks = 0
        assets.open("unicode/17.0.0/GraphemeBreakTest.txt").bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEachIndexed { line, raw ->
                val body = raw.substringBefore('#').trim()
                if (body.isNotEmpty()) {
                    val text = StringBuilder()
                    val boundaries = mutableListOf<Int>()
                    for (token in body.split(Regex("\\s+"))) when (token) {
                        "÷" -> boundaries += text.length
                        "×" -> Unit
                        else -> text.appendCodePoint(token.toInt(16))
                    }
                    cases++
                    for (i in boundaries.lastIndex downTo 1) {
                        val end = boundaries[i]
                        assertEquals("Unicode 17 line ${line + 1}, prefix length $end",
                            end - boundaries[i - 1], Graphemes.lastClusterLength(text.substring(0, end)))
                        checks++
                    }
                }
            }
        }
        assertEquals(766, cases)
        assertEquals(1391, checks)
        android.util.Log.i("MolliKeyTest", "Unicode 17: $cases external cases / $checks prefix boundaries, API ${android.os.Build.VERSION.SDK_INT}")
    }
}
