package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.templates.Templates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class SliceB3StartupAndLocksTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun generationStoreDefersDirectoryCreationUntilFirstWrite() {
        val root = File(temp.root, "lazy-store")
        val store = GenerationStore(root)

        assertFalse("GenerationStore construction must not touch disk", root.exists())
        assertFalse(File(root, "generations").exists())

        assertNull(store.loadActive())
        assertTrue(store.retainedSources().isEmpty())
        assertFalse(store.hasPreservedDraftRecovery())
        assertFalse("Read-only calls on empty store must not create directories", root.exists())

        store.saveDraft("{}")
        assertTrue(File(root, "workspace.json").isFile)
    }

    @Test
    fun configurationListenersRunOutsideHeldLocksWithoutDeadlock() {
        val root = File(temp.root, "lock-test")
        val service = LocalConfigurationService(GenerationStore(root)) { Templates.workspace() }
        val externalPackLock = Any()
        val observedFailure = AtomicReference<Throwable?>(null)
        val draftNotifications = CountDownLatch(1)
        val activeNotifications = CountDownLatch(1)

        val dSub = service.observeDraft {
            runCatching {
                synchronized(externalPackLock) {
                    service.dictionaryPacks()
                    service.active()
                }
            }.onFailure { observedFailure.compareAndSet(null, it) }
            draftNotifications.countDown()
        }
        val aSub = service.observeActive {
            runCatching {
                synchronized(externalPackLock) {
                    service.dictionaryPacks()
                    service.inspectDraft()
                }
            }.onFailure { observedFailure.compareAndSet(null, it) }
            activeNotifications.countDown()
        }

        val executor = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        val futures = (0 until 4).map { worker ->
            executor.submit {
                start.await(5, TimeUnit.SECONDS)
                for (i in 0 until 10) {
                    if (worker % 2 == 0) {
                        synchronized(externalPackLock) {
                            val r = service.createButton("B-$worker-$i")
                            assertTrue(r is EditResult.Applied || r is EditResult.Rejected)
                            assertTrue(service.activate() is ActivateResult.Activated)
                        }
                    } else {
                        service.draft()
                        service.active()
                        service.dictionaryPacks()
                    }
                }
            }
        }
        start.countDown()
        try {
            futures.forEach { it.get(15, TimeUnit.SECONDS) }
            assertTrue(draftNotifications.await(5, TimeUnit.SECONDS))
            assertTrue(activeNotifications.await(5, TimeUnit.SECONDS))
            assertNull(observedFailure.get())
        } finally {
            dSub.cancel()
            aSub.cancel()
            executor.shutdownNow()
        }
    }
}
