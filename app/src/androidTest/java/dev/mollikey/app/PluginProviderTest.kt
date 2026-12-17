package dev.mollikey.app

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mollikey.app.bridge.PluginProvider
import dev.mollikey.core.bridge.Capability
import dev.mollikey.core.bridge.Disclosure
import dev.mollikey.core.bridge.Suggestion
import dev.mollikey.core.bridge.SuggestionRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real Android binding/Messenger; only the connection callback's schedule is controlled. Not a cross-UID test. */
@RunWith(AndroidJUnit4::class)
class PluginProviderTest {
    @get:org.junit.Rule val clipboardSafety = DeviceClipboardSafety()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val target = inst.targetContext

    private class DelayedConnection(context: Context) : ContextWrapper(context) {
        private val connected = CountDownLatch(1)
        private val wrappers = mutableMapOf<ServiceConnection, ServiceConnection>()
        private var deliver: (() -> Unit)? = null

        override fun bindService(intent: Intent, connection: ServiceConnection, flags: Int): Boolean {
            val wrapper = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) {
                    deliver = { connection.onServiceConnected(name, service) }
                    connected.countDown()
                }
                override fun onServiceDisconnected(name: ComponentName) = connection.onServiceDisconnected(name)
                override fun onBindingDied(name: ComponentName) = connection.onBindingDied(name)
                override fun onNullBinding(name: ComponentName) = connection.onNullBinding(name)
            }
            wrappers[connection] = wrapper
            return super.bindService(intent, wrapper, flags)
        }

        override fun unbindService(connection: ServiceConnection) = super.unbindService(wrappers.remove(connection) ?: connection)

        fun awaitBound() = assertTrue("Android delivered a real service binder", connected.await(15, TimeUnit.SECONDS))
        fun release() {
            val callback = checkNotNull(deliver) { "Android has not connected" }
            deliver = null
            callback()
        }
    }

    private fun provider(context: Context) = PluginProvider(context, ComponentName(target, TestPluginService::class.java),
        "Test plugin", setOf(Capability.COMPLETION), Disclosure.UP_TO_PROVIDER)

    private fun request(word: String) = SuggestionRequest(word, null, "en", 3, setOf(Capability.COMPLETION))

    @Test fun cancellationBeforeConnectionDoesNotSendAndTheConnectionRemainsUsable() {
        val delayed = DelayedConnection(target)
        val p = provider(delayed)
        val answered = CountDownLatch(1)
        try {
            inst.runOnMainSync {
                TestPluginService.receivedRequestsForTest = 0
                p.suggest(request("teh")) { throw AssertionError("Cancelled request replied") }
                p.cancel()
            }
            delayed.awaitBound()
            inst.runOnMainSync { delayed.release() }
            inst.waitForIdleSync()
            inst.runOnMainSync {
                assertEquals("A withdrawn word never crosses even the local Messenger boundary", 0, TestPluginService.receivedRequestsForTest)
                p.suggest(request("hel")) { answered.countDown() }
            }
            assertTrue("A fresh request still answers", answered.await(10, TimeUnit.SECONDS))
            inst.runOnMainSync { assertEquals(1, TestPluginService.receivedRequestsForTest) }
        } finally { inst.runOnMainSync { p.close() } }
    }

    @Test fun aReplacementQueuedBeforeConnectionIsTheOnlyRequestSent() {
        val delayed = DelayedConnection(target)
        val p = provider(delayed)
        val answered = CountDownLatch(1)
        var result = emptyList<Suggestion>()
        try {
            inst.runOnMainSync {
                TestPluginService.receivedRequestsForTest = 0
                p.suggest(request("obsolete")) { throw AssertionError("Superseded request replied") }
                p.cancel()
                p.suggest(request("hel")) { result = it; answered.countDown() }
            }
            delayed.awaitBound()
            inst.runOnMainSync { delayed.release() }
            assertTrue("Current request answers after binding", answered.await(10, TimeUnit.SECONDS))
            inst.runOnMainSync {
                assertEquals("Only one message reached the service", 1, TestPluginService.receivedRequestsForTest)
                assertEquals(listOf("hello"), result.map { it.text })
            }
        } finally { inst.runOnMainSync { p.close() } }
    }
}
