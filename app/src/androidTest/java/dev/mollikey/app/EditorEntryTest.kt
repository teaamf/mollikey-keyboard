package dev.mollikey.app

import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mollikey.app.data.Repository
import dev.mollikey.app.ui.MainActivity
import dev.mollikey.core.model.Codec
import dev.mollikey.core.model.Workspace
import dev.mollikey.core.templates.Templates
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * D42 release blocker: the visual editor is reachable from whatever an install left behind, with no JSON. Found on a
 * real phone: a draft saved by an older version failed one rule after an update and "Edit keys" refused to open.
 */
@RunWith(AndroidJUnit4::class)
class EditorEntryTest {
    @get:org.junit.Rule val clipboardSafety = DeviceClipboardSafety()
    @get:Rule val compose = createEmptyComposeRule()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val root = File(ctx.filesDir, "mollikey")
    private val draft = File(root, "workspace.json")
    private var main: ActivityScenario<MainActivity>? = null
    private var saved: String? = null

    @Before fun setUp() { saved = draft.takeIf { it.isFile }?.readText() }
    @After fun tearDown() { main?.close(); saved?.let { draft.writeText(it) } ?: draft.delete() }

    private fun see(text: String, timeoutMs: Long = 20000) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < end) {
            if (compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) return
            SystemClock.sleep(150)
        }
        throw AssertionError("'$text' never appeared")
    }
    private fun click(text: String, inDialog: Boolean = false) {
        see(text)
        compose.onAllNodes(hasText(text) and hasClickAction().let { if (inDialog) it and hasAnyAncestor(isDialog()) else it and !hasAnyAncestor(isDialog()) })
            .onFirst().performClick()
    }
    private fun openEditor() { main = ActivityScenario.launch(MainActivity::class.java) }
    private fun editorIsOpen() = see("Your keyboards")

    @Test fun aCleanInstallOpensTheEditor() {
        draft.delete(); openEditor(); editorIsOpen()
    }

    @Test fun advancedJsonRetriesAnUnreadableSavedDraft() {
        val source = Codec.encode(Templates.workspace())
        assertTrue(root.isDirectory || root.mkdirs())
        draft.writeText(source)
        val retained = File(root, "workspace.json-fixture-preserved")
        assertTrue(draft.renameTo(retained))
        try {
            assertTrue(draft.mkdir())
            openEditor()
            compose.onNodeWithContentDescription("More options").performClick()
            click("Advanced: edit as JSON")
            see("Could not read the saved draft. Check storage and try again.")
            main!!.recreate()
            see("Try again")
            assertEquals(source, retained.readText())
            assertTrue(draft.delete())
            assertTrue(retained.renameTo(draft))
            click("Try again")
            compose.waitUntil(15000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(source, Repository.get(ctx).config.draftJson())
        } finally {
            if (retained.exists()) {
                if (draft.isDirectory) check(draft.delete())
                check(retained.renameTo(draft))
            }
        }
    }

    @Test fun aSuccessfulResetWithAFailedReadDoesNotResaveDiscardedJsonOnExit() {
        val original = Codec.encode(Templates.workspace())
        assertTrue(root.isDirectory || root.mkdirs())
        draft.writeText(original + "\n")
        openEditor()
        compose.onNodeWithContentDescription("More options").performClick()
        click("Advanced: edit as JSON")
        see("Configuration (JSON)")
        compose.onNode(hasSetTextAction()).performTextReplacement(original + "\n\n")
        val retained = File(root, "workspace-reset-fixture-preserved")
        val moved = AtomicBoolean(false)
        val listener = Repository.get(ctx).config.observeDraft {
            if (moved.compareAndSet(false, true)) check(draft.renameTo(retained) && draft.mkdir())
        }
        try {
            click("Reset…")
            click("Reset draft", inDialog = true)
            see("The draft was reset. Could not load it from storage. Try again.")
            assertTrue(moved.get())
            val reset = retained.readText()
            assertFalse(reset.endsWith("\n\n"))
            assertTrue(draft.delete())
            assertTrue(retained.renameTo(draft))
            click("Library")
            see("Packs")
            assertEquals(reset, draft.readText())
        } finally {
            listener.cancel()
            if (retained.exists()) {
                if (draft.isDirectory) check(draft.delete())
                check(retained.renameTo(draft))
            }
        }
    }

    @Test fun aDraftFromAnOlderVersionOpensUpgraded() {
        draft.writeText(inst.context.assets.open("drafts/builtin-before-d35.json").bufferedReader().readText())
        openEditor(); editorIsOpen()
        see("Updated from an older version")
        assertTrue(Repository.get(ctx).config.draft().report!!.errors.isEmpty())
    }

    @Test fun aBrokenDraftExplainsAndRecoversWithoutJson() {
        // One real rule error: an older draft whose Shift key is a dangling reference in a placement.
        val text = Codec.encode(Templates.workspace()).replaceFirst(Regex("\"buttonId\":\\s*\"shift\""), "\"buttonId\": \"no-such-key\"")
        check("no-such-key" in text)
        draft.writeText(text)
        openEditor()
        see("Your draft can't be edited as it is"); see("no-such-key")
        click("Start from the built-in keyboards"); click("Replace the draft", inDialog = true)
        editorIsOpen()
    }

    @Test fun anUnreadableDraftRecoversWithoutJson() {
        draft.writeText("{ not json")
        openEditor()
        see("It can't be read")
        click("Start from the built-in keyboards"); click("Replace the draft", inDialog = true)
        editorIsOpen()
    }

    @Test fun leavingUntouchedJsonKeepsTheConcurrentSchemaUpgradeAndHistory() {
        val config = Repository.get(ctx).config
        val current = Templates.workspace()
        val old = Codec.encode(current.copy(schemaVersion = 2))
        config.nameNextChange("Preparation for JSON visit")
        config.saveDraftJson(Codec.encode(current))
        openEditor(); editorIsOpen()
        compose.waitForIdle()

        // The visual editor is already loaded. Seed older bytes before entering JSON, then run the same
        // draft read a background pack refresh can trigger while JSON is still open.
        val blocker = File(root, ".workspace.json.tmp")
        assertTrue(blocker.mkdir())
        try {
            draft.writeText(old)
            compose.onNodeWithContentDescription("More options").performClick()
            click("Advanced: edit as JSON")
            see("\"schemaVersion\": 2")
        } finally {
            assertTrue(blocker.delete())
        }
        val labels = config.undoLabel() to config.redoLabel()
        assertEquals(Workspace.CURRENT_SCHEMA, config.draft().workspace!!.schemaVersion)
        val upgraded = config.draftJson()
        assertTrue("The fixture must upgrade while the JSON editor is open", upgraded != old)

        val restoredOldBytes = AtomicBoolean(false)
        val subscription = config.observeDraft { if (config.draftJson() == old) restoredOldBytes.set(true) }
        try {
            click("Keyboards")
            editorIsOpen()
            assertFalse("An untouched editor must never write back the old bytes", restoredOldBytes.get())
            assertEquals(upgraded, config.draftJson())
            assertEquals(labels, config.undoLabel() to config.redoLabel())
        } finally {
            subscription.cancel()
        }
    }

    @Test fun aFailedJsonSaveDoesNotPublishThePreviousDraft() {
        val config = Repository.get(ctx).config
        val current = Codec.encode(Templates.workspace())
        config.saveDraftJson(current)
        // Opening the visual editor normally applies a valid saved draft it does not yet have. Establish a live
        // baseline first, then measure only the attempted JSON save after the editor is open.
        assertTrue(config.activate() is dev.mollikey.core.config.ActivateResult.Activated)
        val pointer = File(root, "ACTIVE")
        openEditor(); editorIsOpen()
        compose.onNodeWithContentDescription("More options").performClick()
        click("Advanced: edit as JSON")
        val before = pointer.readText()
        val active = config.active()
        assertEquals(config.draft().bundle, active.bundle)
        val blocker = File(root, ".workspace.json.tmp")
        assertTrue(blocker.mkdir())
        try {
            compose.onNode(hasSetTextAction()).performTextReplacement("{\"schemaVersion\":3}")
            click("Activate")
            see("Could not save your changes. Try Activate again.")
            assertEquals("A failed save must not activate the prior draft", before, pointer.takeIf(File::isFile)?.readText())
            assertEquals(active, config.active())
            assertEquals(current, config.draftJson())
        } finally {
            try { main?.close(); main = null } finally { assertTrue(blocker.delete()) }
        }
    }

    @Test fun aFailedJsonResetKeepsTheOpenTextForASecondAttempt() {
        val config = Repository.get(ctx).config
        val builtIns = Templates.workspace()
        val current = Codec.encode(builtIns.copy(keyboards = builtIns.keyboards.mapIndexed { i, keyboard ->
            if (i == 0) keyboard.copy(name = "Before reset") else keyboard
        }))
        val reset = Codec.encode(builtIns)
        config.saveDraftJson(current)
        assertTrue(config.activate() is dev.mollikey.core.config.ActivateResult.Activated)
        val active = config.active()
        openEditor(); editorIsOpen()
        compose.onNodeWithContentDescription("More options").performClick()
        click("Advanced: edit as JSON")
        val inProgress = "{\"schemaVersion\":3}"
        compose.onNode(hasSetTextAction()).performTextReplacement(inProgress)
        val blocker = File(root, ".workspace.json.tmp")
        assertTrue(blocker.mkdir())
        try {
            click("Reset…"); click("Reset draft", inDialog = true)
            see("Could not save the replacement draft. Try again.")
            compose.onNode(hasSetTextAction()).assertTextContains(inProgress)
            assertEquals(0, compose.onAllNodes(hasText("Draft reset.", substring = false)).fetchSemanticsNodes().size)
            assertEquals(current, config.draftJson())
            assertEquals(active, config.active())
            assertTrue(blocker.delete())

            click("Reset…"); click("Reset draft", inDialog = true)
            see("Draft reset.")
            assertEquals(reset, config.draftJson())
            assertEquals(active, config.active())
            assertEquals(0, compose.onAllNodes(hasText(inProgress, substring = false)).fetchSemanticsNodes().size)
        } finally {
            if (blocker.isDirectory) blocker.delete()
        }
    }

    @Test fun aSavedJsonSubmissionCanBeActivatedAfterAPublicationFailure() {
        val config = Repository.get(ctx).config
        val initial = Codec.encode(Templates.workspace())
        config.saveDraftJson(initial)
        assertTrue(config.activate() is dev.mollikey.core.config.ActivateResult.Activated)
        val active = config.active()
        openEditor(); editorIsOpen()
        compose.onNodeWithContentDescription("More options").performClick()
        click("Advanced: edit as JSON")
        val pending = initial + "\n"
        val blocker = File(root, ".ACTIVE.tmp")
        assertTrue(blocker.mkdir())
        try {
            compose.onNode(hasSetTextAction()).performTextReplacement(pending)
            click("Activate")
            see("Your changes are saved. The keyboard still uses the previous version. Try again.")
            assertEquals(0, compose.onAllNodes(hasText(".ACTIVE.tmp", substring = true)).fetchSemanticsNodes().size)
            assertEquals(pending, config.draftJson())
            assertEquals(active, config.active())
            assertTrue(blocker.delete())

            click("Activate")
            see("Activated (generation")
            assertTrue(active.generation != config.active().generation)
            assertEquals(pending, config.draftJson())
        } finally {
            if (blocker.isDirectory) blocker.delete()
        }
    }

    @Test fun failedJsonSaveOnExitKeepsTheBufferAcrossRecreationAndAllowsRetry() {
        val config = Repository.get(ctx).config
        val initial = Codec.encode(Templates.workspace())
        config.saveDraftJson(initial)
        assertTrue(config.activate() is dev.mollikey.core.config.ActivateResult.Activated)
        val active = config.active()
        openEditor(); editorIsOpen()
        compose.onNodeWithContentDescription("More options").performClick()
        click("Advanced: edit as JSON")
        val pending = initial + "\n"
        val blocker = File(root, ".workspace.json.tmp")
        assertTrue(blocker.mkdir())
        try {
            compose.onNode(hasSetTextAction()).performTextReplacement(pending)
            click("Keyboards")
            see("Could not save your changes. Your edits are still here. Try leaving again.")
            assertEquals(initial, config.draftJson())
            assertEquals(active, config.active())
            main!!.recreate()
            see("Could not save your changes. Your edits are still here. Try leaving again.")
            assertTrue(blocker.delete())
            click("Keyboards")
            editorIsOpen()
            assertEquals(pending, config.draftJson())
        } finally {
            if (blocker.isDirectory) blocker.delete()
        }
    }

    @Test fun aFailedJsonExitCanDiscardOnlyWithConfirmation() {
        val config = Repository.get(ctx).config
        val initial = Codec.encode(Templates.workspace())
        config.saveDraftJson(initial)
        assertTrue(config.activate() is dev.mollikey.core.config.ActivateResult.Activated)
        val active = config.active()
        openEditor(); editorIsOpen()
        compose.onNodeWithContentDescription("More options").performClick()
        click("Advanced: edit as JSON")
        val pending = "{ not json"
        val blocker = File(root, ".workspace.json.tmp")
        assertTrue(blocker.mkdir())
        try {
            compose.onNode(hasSetTextAction()).performTextReplacement(pending)
            click("Keyboards")
            click("Leave without saving…")
            click("Keep editing", inDialog = true)
            compose.onNode(hasSetTextAction()).assertTextContains(pending)

            click("Leave without saving…")
            click("Discard and leave", inDialog = true)
            editorIsOpen()
            assertEquals(initial, config.draftJson())
            assertEquals(active, config.active())
        } finally {
            if (blocker.isDirectory) blocker.delete()
        }
    }
}
