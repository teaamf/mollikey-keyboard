package dev.mollikey.app

import androidx.lifecycle.SavedStateHandle
import dev.mollikey.app.ime.RecentClips
import dev.mollikey.app.ui.JsonDraftEditor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppM4UnitTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun recentClipsHistoryExpiresAfterOneHourTtl() {
        var now = 1_000L
        val history = RecentClips.ClipHistory { now }
        history.record("copied-alpha")
        now += RecentClips.TTL_MS
        assertEquals(listOf("copied-alpha"), history.current().map { it.text })

        // Strictly past 1 hour: evicted on read.
        now += 1L
        assertTrue(history.current().isEmpty())
    }

    @Test fun jsonDraftEditorRestoresUnsavedScratchWithoutBundleBloat() {
        val scratch = temp.newFile("json-scratch.json").apply { delete() }
        val handle = SavedStateHandle()
        val first = JsonDraftEditor(handle, scratch)
        first.source = """{"schemaVersion":2}"""
        first.text = """{"schemaVersion":2, broken"""
        first.refusedExit = JsonDraftEditor.Exit(null)
        first.persistScratch()

        assertEquals(true, handle.get<Boolean>("hasScratch"))
        assertFalse("JSON text itself must not bloat SavedStateHandle", handle.keys().any { it.contains("broken") || handle.get<Any>(it)?.toString()?.contains("broken") == true })

        val recreated = JsonDraftEditor(handle, scratch)
        recreated.restoreFrom("""{"schemaVersion":2}""")
        assertEquals("""{"schemaVersion":2, broken""", recreated.text)
        assertEquals(JsonDraftEditor.Exit(null), recreated.refusedExit)
        assertEquals("Restored your unsaved edits.", recreated.message)

        recreated.clearScratch()
        assertFalse(scratch.isFile)
        assertEquals(false, handle.get<Boolean>("hasScratch"))
    }
}
