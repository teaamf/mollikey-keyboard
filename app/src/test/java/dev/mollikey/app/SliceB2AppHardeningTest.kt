package dev.mollikey.app

import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.DeadObjectException
import android.os.RemoteException
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import dev.mollikey.app.bridge.AndroidSpellCheckerProvider
import dev.mollikey.app.bridge.PluginProvider
import dev.mollikey.app.ime.sanitizeMimeTypes
import dev.mollikey.app.ui.packOf
import dev.mollikey.app.ui.readStreamWithHeader
import dev.mollikey.core.bridge.Availability
import dev.mollikey.core.bridge.Capability
import dev.mollikey.core.bridge.Suggestion
import dev.mollikey.core.bridge.SuggestionRequest
import dev.mollikey.core.bridge.WordEngine
import dev.mollikey.core.bridge.WordStore
import dev.mollikey.core.model.InstalledPack
import dev.mollikey.core.model.Kind
import dev.mollikey.core.model.Workspace
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale

class SliceB2AppHardeningTest {

    private class FakeSession(
        var throwOnDisconnected: Throwable? = null,
        var throwOnGetSuggestions: Throwable? = null,
        var throwOnCancel: Throwable? = null,
        var throwOnClose: Throwable? = null,
    ) : AndroidSpellCheckerProvider.SessionHandle {
        var lastSeq: Int = -1
        var getSuggestionsCalls = 0
        var cancelCalls = 0
        var closeCalls = 0
        override val isDisconnected: Boolean
            get() {
                throwOnDisconnected?.let { throw it }
                return false
            }

        override fun getSuggestions(word: String, cookie: Int, seq: Int, maxResults: Int) {
            getSuggestionsCalls++
            lastSeq = seq
            throwOnGetSuggestions?.let { throw it }
        }

        override fun cancel() {
            cancelCalls++
            throwOnCancel?.let { throw it }
        }

        override fun close() {
            closeCalls++
            throwOnClose?.let { throw it }
        }
    }

    private class FakeOps(
        var servicePresent: Boolean = true,
        var throwOnEnabled: Throwable? = null,
        var throwOnCurrentChecker: Throwable? = null,
        var throwOnServiceId: Throwable? = null,
        var throwOnRecipient: Throwable? = null,
        var throwOnSettings: Throwable? = null,
        var throwOnNewSession: Throwable? = null,
        var sessionFactory: () -> AndroidSpellCheckerProvider.SessionHandle? = { FakeSession() },
    ) : AndroidSpellCheckerProvider.Ops {
        override fun hasService(): Boolean = servicePresent
        override fun isEnabled(): Boolean {
            throwOnEnabled?.let { throw it }
            return true
        }
        override fun hasCurrentChecker(): Boolean {
            throwOnCurrentChecker?.let { throw it }
            return true
        }
        override fun currentServiceId(): String? {
            throwOnServiceId?.let { throw it }
            return "com.example/.SpellService"
        }
        override fun currentRecipientLabel(): String? {
            throwOnRecipient?.let { throw it }
            return "Example Spell"
        }
        override fun settingsIntent(): Intent? {
            throwOnSettings?.let { throw it }
            return null
        }
        override fun newSession(locale: Locale?, listener: SpellCheckerSession.SpellCheckerSessionListener): AndroidSpellCheckerProvider.SessionHandle? {
            throwOnNewSession?.let { throw it }
            return sessionFactory()
        }
    }

    @Test
    fun spellCheckerHandlesBinderAndRuntimeExceptionsWithoutCrashing() {
        val exceptions = listOf(
            DeadObjectException("dead"),
            IllegalStateException("illegal"),
            SecurityException("denied"),
            RuntimeException("binder failure"),
        )
        for (ex in exceptions) {
            val ops = FakeOps(
                throwOnEnabled = ex,
                throwOnCurrentChecker = ex,
                throwOnServiceId = ex,
                throwOnRecipient = ex,
                throwOnSettings = ex,
                throwOnNewSession = ex,
            )
            val provider = AndroidSpellCheckerProvider(ops) { 1000L }
            assertTrue(provider.availability() is Availability.Unavailable)
            assertNull(provider.settingsIntent())
            assertTrue(provider.info.dataUse.recipient.contains("chosen in Android settings"))
            var got: List<Suggestion>? = null
            provider.suggest(SuggestionRequest("teh", null, "en", 3, setOf(Capability.SPELLING))) { got = it }
            assertEquals(emptyList<Suggestion>(), got)

            val badSession = FakeSession(
                throwOnDisconnected = ex,
                throwOnGetSuggestions = ex,
                throwOnCancel = ex,
                throwOnClose = ex,
            )
            val opsWithBadSession = FakeOps(sessionFactory = { badSession })
            val p2 = AndroidSpellCheckerProvider(opsWithBadSession) { 1000L }
            var got2: List<Suggestion>? = null
            p2.suggest(SuggestionRequest("teh", null, "en", 3, setOf(Capability.SPELLING))) { got2 = it }
            assertEquals("Failed getSuggestions must reply empty", emptyList<Suggestion>(), got2)
            assertFalse("Failed getSuggestions must close session", p2.isOpen)
            p2.cancel()
            p2.close()
        }
    }

    @Test
    fun deadServiceRecoversOnceAndFastFailsOnSecondFailureWithoutStallDelay() {
        val req = SuggestionRequest("teh", null, "en", 3, setOf(Capability.SPELLING))
        val deadFailures = listOf(
            DeadObjectException("dead"),
            RemoteException("remote"),
            RuntimeException("wrapped", DeadObjectException("inner-dead")),
        )
        for (ex in deadFailures) {
            val badSession = FakeSession(throwOnGetSuggestions = ex)
            val provider = AndroidSpellCheckerProvider(FakeOps(sessionFactory = { badSession })) { 1000L }

            // 1st failure: allows 1 fresh session retry (!isGivenUp) while closing dead session
            var r1: List<Suggestion>? = null
            provider.suggest(req) { r1 = it }
            assertEquals(emptyList<Suggestion>(), r1)
            assertFalse(provider.isOpen)
            assertFalse("1st failure must allow one fresh session recovery", TestHooks.isGivenUp(provider))
            assertEquals(Availability.Available, provider.availability())
            assertEquals(1, badSession.getSuggestionsCalls)

            // 2nd failure at the same timestamp (no 2000ms stall): fast-fails and marks Unavailable
            var r2: List<Suggestion>? = null
            provider.suggest(req) { r2 = it }
            assertEquals(emptyList<Suggestion>(), r2)
            assertFalse(provider.isOpen)
            assertTrue("2nd failure must give up immediately", TestHooks.isGivenUp(provider))
            assertTrue(provider.availability() is Availability.Unavailable)
            assertEquals(2, badSession.getSuggestionsCalls)

            // 3rd call short-circuits without touching the session
            var r3: List<Suggestion>? = null
            provider.suggest(req) { r3 = it }
            assertEquals(emptyList<Suggestion>(), r3)
            assertEquals(2, badSession.getSuggestionsCalls)

            // Closing resets StallGuard so a subsequent open tries again
            provider.close()
            assertFalse(TestHooks.isGivenUp(provider))
            assertEquals(Availability.Available, provider.availability())
        }

        // First failure followed by a working session succeeds and clears restart state
        var failOnce = true
        val flakySession = FakeSession()
        val recovering = AndroidSpellCheckerProvider(FakeOps(sessionFactory = {
            if (failOnce) {
                failOnce = false
                FakeSession(throwOnGetSuggestions = DeadObjectException("killed once"))
            } else {
                flakySession
            }
        })) { 1000L }
        recovering.suggest(req) {}
        assertFalse(TestHooks.isGivenUp(recovering))
        var recoveredReply: List<Suggestion>? = null
        recovering.suggest(req) { recoveredReply = it }
        recovering.handleSuggestions(
            cookie = AndroidSpellCheckerProvider.COOKIE,
            sequence = flakySession.lastSeq,
            attrs = SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO,
            suggestions = listOf("the"),
        )
        assertEquals(listOf("the"), recoveredReply?.map { it.text })
        assertFalse(TestHooks.isGivenUp(recovering))

        // DeadObjectException thrown by newSession also fast-fails after 1 retry
        val deadOpsProvider = AndroidSpellCheckerProvider(FakeOps(throwOnNewSession = DeadObjectException("bind failed"))) { 1000L }
        deadOpsProvider.suggest(req) {}
        assertFalse(TestHooks.isGivenUp(deadOpsProvider))
        deadOpsProvider.suggest(req) {}
        assertTrue(TestHooks.isGivenUp(deadOpsProvider))
        assertTrue(deadOpsProvider.availability() is Availability.Unavailable)
    }

    @Test
    fun spellCheckerValidatesPendingAndCookieAndSequenceBeforeStallAnswered() {
        var now = 1000L
        val session = FakeSession()
        val provider = AndroidSpellCheckerProvider(FakeOps(sessionFactory = { session })) { now }
        val req = SuggestionRequest("teh", null, "en", 3, setOf(Capability.SPELLING))

        // 1. Send request 1 and let it stall > 2000ms
        var r1Calls = 0
        provider.suggest(req) { r1Calls++ }
        now += 2500L

        // 2. Request 2 restarts session and marks StallGuard.restarted = true
        val replies = mutableListOf<List<Suggestion>>()
        provider.suggest(req) { replies += it }
        val activeSeq = session.lastSeq

        // 3. Deliver bogus cookie, bogus sequence, and post-cancel replies: none may reset StallGuard
        provider.handleSuggestions(
            cookie = AndroidSpellCheckerProvider.COOKIE + 1,
            sequence = activeSeq,
            attrs = SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO,
            suggestions = listOf("spoofed"),
        )
        provider.handleSuggestions(
            cookie = AndroidSpellCheckerProvider.COOKIE,
            sequence = activeSeq - 1,
            attrs = SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO,
            suggestions = listOf("stale"),
        )
        assertTrue("Bogus callbacks must not trigger reply", replies.isEmpty())

        // 4. Advance past second stall: if StallGuard.answered() had been called prematurely, this would NOT give up
        now += 2500L
        provider.suggest(req) { replies += it }
        assertTrue("StallGuard must give up after un-answered restarted request", TestHooks.isGivenUp(provider))
        assertTrue(provider.availability() is Availability.Unavailable)
        assertEquals(listOf(emptyList<Suggestion>()), replies)

        // 5. After close(), a valid matching cookie+sequence reply succeeds and resets stall state
        provider.close()
        assertFalse(TestHooks.isGivenUp(provider))
        replies.clear()
        provider.suggest(req) { replies += it }
        val goodSeq = session.lastSeq
        provider.handleSuggestions(
            cookie = AndroidSpellCheckerProvider.COOKIE,
            sequence = goodSeq,
            attrs = SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO,
            suggestions = listOf("the"),
        )
        assertEquals(listOf(listOf("the")), replies.map { list -> list.map { it.text } })
    }

    @Test
    fun pluginProviderSenderAndDiscoveryRules() {
        // External package: requires exact expectedUid, never allows -1
        assertFalse(PluginProvider.isValidReplySender(sendingUid = -1, expectedUid = 10123, myUid = 10050, samePackageDebug = false))
        assertFalse(PluginProvider.isValidReplySender(sendingUid = 10050, expectedUid = 10123, myUid = 10050, samePackageDebug = false))
        assertFalse(PluginProvider.isValidReplySender(sendingUid = 10999, expectedUid = 10123, myUid = 10050, samePackageDebug = false))
        assertFalse(PluginProvider.isValidReplySender(sendingUid = -1, expectedUid = null, myUid = 10050, samePackageDebug = false))
        assertTrue(PluginProvider.isValidReplySender(sendingUid = 10123, expectedUid = 10123, myUid = 10050, samePackageDebug = false))

        // Same-package debug build: allows -1 or myUid, rejects foreign UID
        assertTrue(PluginProvider.isValidReplySender(sendingUid = -1, expectedUid = 10050, myUid = 10050, samePackageDebug = true))
        assertTrue(PluginProvider.isValidReplySender(sendingUid = 10050, expectedUid = 10050, myUid = 10050, samePackageDebug = true))
        assertFalse(PluginProvider.isValidReplySender(sendingUid = 10123, expectedUid = 10050, myUid = 10050, samePackageDebug = true))

        // Discovery eligibility
        assertTrue("External exported with no permission", PluginProvider.isEligibleService(
            "com.ext.plugin", "dev.mollikey.app", debuggable = false, exported = true, flags = 0, permission = null, hasPermission = { false }
        ))
        assertFalse("External unexported rejected", PluginProvider.isEligibleService(
            "com.ext.plugin", "dev.mollikey.app", debuggable = true, exported = false, flags = 0, permission = null, hasPermission = { true }
        ))
        assertFalse("External isolatedProcess rejected", PluginProvider.isEligibleService(
            "com.ext.plugin", "dev.mollikey.app", debuggable = true, exported = true, flags = ServiceInfo.FLAG_ISOLATED_PROCESS, permission = null, hasPermission = { true }
        ))
        assertFalse("External ungranted permission rejected", PluginProvider.isEligibleService(
            "com.ext.plugin", "dev.mollikey.app", debuggable = true, exported = true, flags = 0, permission = "com.ext.PERM", hasPermission = { false }
        ))
        assertTrue("External granted permission accepted", PluginProvider.isEligibleService(
            "com.ext.plugin", "dev.mollikey.app", debuggable = true, exported = true, flags = 0, permission = "com.ext.PERM", hasPermission = { true }
        ))
        assertFalse("Same-package release rejected", PluginProvider.isEligibleService(
            "dev.mollikey.app", "dev.mollikey.app", debuggable = false, exported = true, flags = 0, permission = null, hasPermission = { true }
        ))
        assertTrue("Same-package debug exempted even when unexported", PluginProvider.isEligibleService(
            "dev.mollikey.app", "dev.mollikey.app", debuggable = true, exported = false, flags = 0, permission = null, hasPermission = { false }
        ))
        assertFalse("Same-package debug still rejects isolatedProcess", PluginProvider.isEligibleService(
            "dev.mollikey.app", "dev.mollikey.app", debuggable = true, exported = false, flags = ServiceInfo.FLAG_ISOLATED_PROCESS, permission = null, hasPermission = { false }
        ))
    }

    @Test
    fun sanitizeContentMimeTypesFiltersHostileEntries() {
        val raw = arrayOf(
            null,
            "",
            "   ",
            "image/*",
            "AUDIO/WAV",
            "image/png\n",
            "image/\u202Epng",
            "*/png",
            "not-a-mime",
            "image/../../etc",
            "image/" + "a".repeat(130),
            "*/*",
        )
        assertEquals(listOf("image/*", "audio/wav", "*/*"), sanitizeMimeTypes(raw))
    }

    @Test
    fun readStreamWithHeaderPeeksWithoutMarkResetAndCapsNonPkBeforeLargeAllocation() {
        class NonMarkableStream(private val data: ByteArray) : InputStream() {
            var bytesRead = 0
                private set
            private var pos = 0
            override fun markSupported(): Boolean = false
            override fun mark(readlimit: Int) = throw UnsupportedOperationException("mark not supported")
            override fun reset() = throw IOException("reset not supported")
            override fun read(): Int {
                if (pos >= data.size) return -1
                bytesRead++
                return data[pos++].toInt() and 0xFF
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= data.size) return -1
                val n = minOf(len, data.size - pos)
                System.arraycopy(data, pos, b, off, n)
                pos += n
                bytesRead += n
                return n
            }
        }

        // Pack-only route: huge non-PK payload stops after reading only 4 header bytes
        val hugeJson = ("{\"schemaVersion\":3}" + " ".repeat(10_000_000)).toByteArray()
        val packOnlyNonPk = NonMarkableStream(hugeJson)
        assertNull(readStreamWithHeader(packOnlyNonPk, zipLimit = 96 * 1024 * 1024, nonZipLimit = null))
        assertTrue("Must refuse non-PK after header peek, read=${packOnlyNonPk.bytesRead}", packOnlyNonPk.bytesRead <= 4)

        // Import route: non-PK capped at 2 MB, PK ZIP allowed up to 96 MB
        val nonPkOver2Mb = NonMarkableStream(hugeJson)
        assertNull(readStreamWithHeader(nonPkOver2Mb, zipLimit = 96 * 1024 * 1024, nonZipLimit = 2 * 1024 * 1024))
        assertTrue("Non-PK import must stop near 2 MB, read=${nonPkOver2Mb.bytesRead}", nonPkOver2Mb.bytesRead <= 2 * 1024 * 1024 + 8192)

        val pkOver2Mb = ByteArray(3 * 1024 * 1024).apply {
            this[0] = 'P'.code.toByte(); this[1] = 'K'.code.toByte(); this[2] = 3; this[3] = 4
        }
        val gotPk = readStreamWithHeader(NonMarkableStream(pkOver2Mb), zipLimit = 96 * 1024 * 1024, nonZipLimit = 2 * 1024 * 1024)
        assertNotNull("PK ZIP > 2 MB must be allowed up to zipLimit", gotPk)
        assertEquals(pkOver2Mb.size, gotPk!!.size)

        val smallJson = "{\"format\":\"mollikey.keyboard-package\"}".toByteArray()
        val gotJson = readStreamWithHeader(NonMarkableStream(smallJson), zipLimit = 96 * 1024 * 1024, nonZipLimit = 2 * 1024 * 1024)
        assertArrayEquals(smallJson, gotJson)
    }

    @Test
    fun packOfStripsControlAndBidiBeforeBlankFallback() {
        val pack = InstalledPack("org.example.board", "\u202E\u0007\u200F", 1, "CC0-1.0", objects = listOf("KEYBOARD:board"))
        assertEquals("org.example.board", packOf(Workspace(packs = listOf(pack)), Kind.KEYBOARD, "board"))

        val dirty = InstalledPack("org.example.named", "My\u202E\u0007Pack\u200D", 1, "CC0-1.0", objects = listOf("KEYBOARD:board"))
        assertEquals("MyPack\u200D", packOf(Workspace(packs = listOf(dirty)), Kind.KEYBOARD, "board"))
    }

    @Test
    fun imeWordEngineGuardSurvivesInvalidLanguageTagsWhileWordStoreRejectsThem() {
        val dir = java.nio.file.Files.createTempDirectory("slice-b2-app-words").toFile()
        try {
            val store = WordStore(dir)
            val engine = WordEngine({ tag -> runCatching { store.lexicon(tag) }.getOrNull() }, listOf("hello world"))
            var got = emptyList<Suggestion>()
            engine.suggest(SuggestionRequest("hel", null, "x-../../evil", 3, setOf(Capability.COMPLETION))) { got = it }
            assertEquals(listOf("hello world"), got.map { it.text })
            assertThrows(IllegalArgumentException::class.java) { store.lexicon("x-../../evil") }
            assertThrows(IllegalArgumentException::class.java) { store.learn("x-../../evil", "hello", null) }
        } finally {
            dir.deleteRecursively()
        }
    }
}
