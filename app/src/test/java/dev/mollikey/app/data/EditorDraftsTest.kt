package dev.mollikey.app.data

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.ConfigurationService
import dev.mollikey.core.config.DraftState
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.templates.Templates
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EditorDraftsTest {
    @get:Rule val temp = TemporaryFolder()
    private val store by lazy { GenerationStore(temp.root) }
    private val config by lazy { LocalConfigurationService(store) { Templates.workspace() } }

    @Test fun aSavedEditStillPublishesAfterTheWaitingScreenCloses() = onMain { main, process ->
        val editor = EditorDrafts(config, process, main, applyDelayMs = 0)
        editor.load()
        val saved = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val screen = launch {
            editor.save({
                config.setAppKeyHeight(65f).also {
                    assertTrue(it is EditResult.Applied)
                    saved.complete(Unit)
                    assertTrue(release.await(10, TimeUnit.SECONDS))
                }
            }) { (it as? EditResult.Applied)?.state }.await()
        }
        try {
            withTimeout(10_000) { saved.await() }
            screen.cancelAndJoin()
            assertNull(store.activeGeneration())
            release.countDown()
            waitFor { editor.view.live == EditorDrafts.Live.ON && editor.view.draft?.workspace?.app?.keyHeightDp == 65f }
            assertEquals(config.draftJson(), store.sourceOf(requireNotNull(store.activeGeneration())))
        } finally {
            release.countDown()
        }
    }

    @Test fun aDelayedOlderFailureCannotReplaceTheLatestSuccessfulStatus() = onMain { main, process ->
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val oldReturned = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val delayed = object : ConfigurationService by config {
            override fun activateIfCurrent(draft: DraftState): ActivateResult? {
                if (calls.getAndIncrement() != 0) return config.activateIfCurrent(draft)
                entered.complete(Unit)
                assertTrue(release.await(10, TimeUnit.SECONDS))
                oldReturned.complete(Unit)
                return ActivateResult.Failed("older request")
            }
        }
        val editor = EditorDrafts(delayed, process, main, applyDelayMs = 0)
        editor.load()
        val observers = process.coroutineContext.job.children.toSet()
        try {
            editor.save({ config.setAppKeyHeight(65f) }) { (it as? EditResult.Applied)?.state }.await()
            withTimeout(10_000) { entered.await() }
            val olderJob = process.coroutineContext.job.children.single { it.isActive && it !in observers }
            editor.save({ config.setAppKeyHeight(70f) }) { (it as? EditResult.Applied)?.state }.await()
            waitFor { editor.view.live == EditorDrafts.Live.ON }
            val latest = editor.view
            assertEquals(70f, latest.draft?.workspace?.app?.keyHeightDp)
            release.countDown()
            withTimeout(10_000) { oldReturned.await(); olderJob.join() }
            assertEquals(latest, editor.view)
            editor.load()
            assertEquals(latest, editor.view)
            assertNull(editor.view.problem)
            assertEquals(config.draftJson(), store.sourceOf(requireNotNull(store.activeGeneration())))
        } finally {
            release.countDown()
        }
    }

    @Test fun aSupersededActivationKeepsTheEditorMountedWhileUndoFinishes() = onMain { main, process ->
        assertTrue(config.activate() is ActivateResult.Activated)
        val activationStarted = CompletableDeferred<Unit>()
        val allowActivationToReturn = CountDownLatch(1)
        val undoWritten = CompletableDeferred<Unit>()
        val allowUndoToReturn = CountDownLatch(1)
        val activations = AtomicInteger()
        val delayed = object : ConfigurationService by config {
            override fun activateIfCurrent(draft: DraftState): ActivateResult? {
                if (activations.getAndIncrement() == 0) {
                    activationStarted.complete(Unit)
                    assertTrue(allowActivationToReturn.await(10, TimeUnit.SECONDS))
                }
                return config.activateIfCurrent(draft)
            }
        }
        val editor = EditorDrafts(delayed, process, main, applyDelayMs = 0)
        editor.load()
        val original = config.draftJson()
        val backgroundJobs = process.coroutineContext.job.children.toSet()
        try {
            editor.save({ config.setAppKeyHeight(65f) }) { (it as? EditResult.Applied)?.state }.await()
            withTimeout(10_000) { activationStarted.await() }
            val superseded = process.coroutineContext.job.children.single { it.isActive && it !in backgroundJobs }
            val undo = editor.save({
                config.undo().also {
                    assertTrue(it is EditResult.Applied)
                    undoWritten.complete(Unit)
                    assertTrue(allowUndoToReturn.await(10, TimeUnit.SECONDS))
                }
            }) { (it as? EditResult.Applied)?.state }
            withTimeout(10_000) { undoWritten.await() }
            assertEquals(original, config.draftJson())
            allowActivationToReturn.countDown()
            withTimeout(10_000) { superseded.join() }
            assertNotNull("A superseded publication must keep the open editor mounted", editor.view.draft)

            allowUndoToReturn.countDown()
            withTimeout(10_000) { undo.await() }
            waitFor { editor.view.live == EditorDrafts.Live.ON && editor.view.draft?.workspace?.app?.keyHeightDp == null }
            assertEquals(original, store.sourceOf(requireNotNull(store.activeGeneration())))
        } finally {
            allowActivationToReturn.countDown()
            allowUndoToReturn.countDown()
        }
    }

    @Test fun anOutsideJsonSaveRefreshesTheEditorWithoutPublishingTheDraft() = onMain { main, process ->
        val editor = EditorDrafts(config, process, main, applyDelayMs = 0)
        editor.load()
        val original = config.draftJson()
        val newer = "$original\n"
        withContext(Dispatchers.Default) { config.saveDraftJson(newer) }
        waitFor { editor.view.live == EditorDrafts.Live.BEHIND || store.activeGeneration() != null }
        assertEquals(newer, config.draftJson())
        assertNull("An outside JSON save cannot activate", store.activeGeneration())

        withContext(Dispatchers.Default) { config.activateJson(newer, edited = false) }
        waitFor { editor.view.live == EditorDrafts.Live.ON }
        assertEquals(newer, store.sourceOf(requireNotNull(store.activeGeneration())))
    }

    @Test fun reloadingEditorPreservesStickyFailureUntilExplicitRetry() = onMain { main, process ->
        val calls = AtomicInteger()
        val failingOnce = object : ConfigurationService by config {
            override fun activateIfCurrent(draft: DraftState): ActivateResult? {
                if (calls.getAndIncrement() == 0) return ActivateResult.Failed("transient disk failure")
                return config.activateIfCurrent(draft)
            }
        }
        val editor = EditorDrafts(failingOnce, process, main, applyDelayMs = 0)
        editor.load()
        editor.save({ config.setAppKeyHeight(65f) }) { (it as? EditResult.Applied)?.state }.await()
        waitFor { editor.view.live == EditorDrafts.Live.BEHIND }
        assertNull("Sticky activation failure must leave store unactivated until retry", store.activeGeneration())

        // Recreating MainActivity (load()) must preserve the sticky failure warning until the author explicitly retries.
        editor.load()
        waitFor { editor.view.live == EditorDrafts.Live.BEHIND }
        assertNull("load() must not silently retry over a sticky publication failure", store.activeGeneration())

        editor.retry()
        waitFor { editor.view.live == EditorDrafts.Live.ON }
        assertEquals(65f, store.sourceOf(requireNotNull(store.activeGeneration()))?.let { dev.mollikey.core.model.Codec.decode(it) }.let { (it as? dev.mollikey.core.model.Codec.Result.Ok)?.workspace?.app?.keyHeightDp })
    }

    private fun onMain(test: suspend CoroutineScope.(CoroutineDispatcher, CoroutineScope) -> Unit) {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { main ->
            runBlocking(main) {
                val process = CoroutineScope(SupervisorJob() + main)
                try { test(main, process) } finally { process.cancel() }
            }
        }
    }

    private suspend fun waitFor(condition: () -> Boolean) = withTimeout(10_000) {
        while (!condition()) delay(10)
    }
}
