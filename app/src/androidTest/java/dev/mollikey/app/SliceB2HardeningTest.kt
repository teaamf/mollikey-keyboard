package dev.mollikey.app

import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Parcel
import android.os.Parcelable
import android.os.SystemClock
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputContentInfo
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mollikey.app.bridge.AndroidPersonalWords
import dev.mollikey.app.bridge.PluginProvider
import dev.mollikey.app.data.Repository
import dev.mollikey.app.ime.AndroidEditor
import dev.mollikey.app.ime.AndroidPlatform
import dev.mollikey.core.assets.DirectoryAssetStore
import dev.mollikey.core.bridge.Capability
import dev.mollikey.core.bridge.Disclosure
import dev.mollikey.core.bridge.PluginProtocol
import dev.mollikey.core.bridge.Suggestion
import dev.mollikey.core.bridge.SuggestionRequest
import dev.mollikey.core.bridge.WordStore
import dev.mollikey.core.model.Asset
import dev.mollikey.core.model.AssetType
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class SliceB2HardeningTest {
    @get:Rule val clipboardSafety = DeviceClipboardSafety()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val repo = Repository.get(ctx)

    private class CustomParcelable(val value: String) : Parcelable {
        override fun describeContents() = 0
        override fun writeToParcel(dest: Parcel, flags: Int) { dest.writeString(value) }
        companion object CREATOR : Parcelable.Creator<CustomParcelable> {
            override fun createFromParcel(source: Parcel) = CustomParcelable(source.readString().orEmpty())
            override fun newArray(size: Int) = arrayOfNulls<CustomParcelable>(size)
        }
    }

    @Test
    fun personalWordsRecreatesLifetimeAndObserverAcrossClose() {
        val uri = Uri.parse("content://${ctx.packageName}.testwords/words")
        val resolver = ctx.contentResolver
        val provider = AndroidPersonalWords(ctx, uri)
        try {
            TestPersonalWordsProvider.mode = "ok"
            resolver.delete(uri, null, null)
            resolver.insert(uri, ContentValues().apply {
                put("word", "mollifirst"); put("frequency", 1); put("locale", "en_GB")
            })
            inst.waitForIdleSync()

            var first = emptyList<String>()
            provider.suggest(SuggestionRequest("molli", null, "en-GB", 3)) { first = it.map { s -> s.text } }
            assertEquals(listOf("mollifirst"), first)
            assertTrue("Lifetime must register ContentObserver on load", TestHooks.isObserving(provider))

            provider.close()
            assertFalse("close() must close Lifetime and unregister ContentObserver", TestHooks.isObserving(provider))

            resolver.delete(uri, null, null)
            resolver.insert(uri, ContentValues().apply {
                put("word", "mollisecond"); put("frequency", 1); put("locale", "en_GB")
            })
            inst.waitForIdleSync()

            var second = emptyList<String>()
            provider.suggest(SuggestionRequest("molli", null, "en-GB", 3)) { second = it.map { s -> s.text } }
            assertEquals(listOf("mollisecond"), second)
            assertTrue("load() after close() must recreate Lifetime and re-register observer", TestHooks.isObserving(provider))

            // Verify the recreated observer still delivers invalidation callbacks.
            resolver.insert(uri, ContentValues().apply {
                put("word", "mollithird"); put("frequency", 1); put("locale", "en_GB")
            })
            val deadline = SystemClock.uptimeMillis() + 3000
            while (!provider.status.startsWith("Personal words changed") && SystemClock.uptimeMillis() < deadline) {
                inst.waitForIdleSync()
                SystemClock.sleep(20)
            }
            assertTrue("Recreated observer must observe changes: ${provider.status}", provider.status.startsWith("Personal words changed"))
        } finally {
            provider.close()
            TestPersonalWordsProvider.mode = "ok"
            resolver.delete(uri, null, null)
        }
    }

    @Test
    fun pluginProviderRejectsStaleTokenSpoofedUidAndCustomParcelableBundle() {
        val discovered = PluginProvider.discover(ctx)
        assertTrue("Debug build must still discover TestPluginService", discovered.any { it.info.id == "plugin:${ctx.packageName}/.TestPluginService" })

        val capturedReplies = mutableListOf<Pair<Int, Messenger>>()
        val fakeService = Messenger(Handler(Looper.getMainLooper()) { m ->
            if (m.what == PluginProtocol.MSG_SUGGEST) {
                capturedReplies += m.arg1 to m.replyTo
            }
            true
        })
        val interceptingContext = object : ContextWrapper(ctx) {
            override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
                conn.onServiceConnected(service.component!!, fakeService.binder)
                return true
            }
            override fun unbindService(conn: ServiceConnection) = Unit
        }
        val provider = PluginProvider(
            interceptingContext,
            ComponentName(ctx, TestPluginService::class.java),
            "Test plugin",
            setOf(Capability.COMPLETION),
            Disclosure.UP_TO_PROVIDER,
        )
        val req = SuggestionRequest("hel", null, "en", 3, setOf(Capability.COMPLETION))
        try {
            // Request 1 -> capture replyTo1, then supersede with Request 2
            val r1Replies = mutableListOf<List<Suggestion>>()
            val r2Latch = CountDownLatch(1)
            var r2Result = emptyList<Suggestion>()
            inst.runOnMainSync {
                provider.suggest(req) { r1Replies += it }
                provider.cancel()
                provider.suggest(req) { r2Result = it; r2Latch.countDown() }
            }
            inst.waitForIdleSync()
            assertEquals(2, capturedReplies.size)
            val (seq1, replyTo1) = capturedReplies[0]
            val (seq2, replyTo2) = capturedReplies[1]
            assertTrue(seq2 > seq1)

            // 1. Stale replyTo1 replaying seq2 must be rejected by activeReplyToken === myToken
            replyTo1.send(Message.obtain(null, PluginProtocol.MSG_SUGGESTIONS).apply {
                arg1 = seq2
                data = Bundle().apply {
                    putStringArrayList(PluginProtocol.KEY_TEXTS, arrayListOf("spoofed-stale"))
                    putStringArrayList(PluginProtocol.KEY_KINDS, arrayListOf("COMPLETION"))
                }
            })
            inst.waitForIdleSync()
            assertTrue("Stale replyTo1 must not answer request 1", r1Replies.isEmpty())
            assertEquals("Stale replyTo1 must not consume request 2", 1L, r2Latch.count)

            // 2. Spoofed sendingUid must be rejected before unparceling without consuming request 2
            inst.runOnMainSync {
                val token2 = TestHooks.activeReplyToken(provider)!!
                val badUidMsg = Message.obtain(null, PluginProtocol.MSG_SUGGESTIONS).apply {
                    arg1 = seq2
                    sendingUid = 99999
                    data = Bundle().apply {
                        putStringArrayList(PluginProtocol.KEY_TEXTS, arrayListOf("spoofed-uid"))
                        putStringArrayList(PluginProtocol.KEY_KINDS, arrayListOf("COMPLETION"))
                    }
                }
                provider.handleReply(token2, badUidMsg)
            }
            assertEquals("Spoofed sendingUid must not consume request 2", 1L, r2Latch.count)

            // 3. Real replyTo2 with valid sender answers request 2
            replyTo2.send(Message.obtain(null, PluginProtocol.MSG_SUGGESTIONS).apply {
                arg1 = seq2
                data = Bundle().apply {
                    putStringArrayList(PluginProtocol.KEY_TEXTS, arrayListOf("hello"))
                    putStringArrayList(PluginProtocol.KEY_KINDS, arrayListOf("COMPLETION"))
                }
            })
            assertTrue(r2Latch.await(5, TimeUnit.SECONDS))
            assertEquals(listOf("hello"), r2Result.map { it.text })

            // 4. External package context rejects in-process sendingUid == -1
            val externalContext = object : ContextWrapper(interceptingContext) {
                override fun getPackageName(): String = "com.external.untrusted"
            }
            val externalProvider = PluginProvider(
                externalContext,
                ComponentName(ctx, TestPluginService::class.java),
                "External",
                setOf(Capability.COMPLETION),
                Disclosure.UP_TO_PROVIDER,
                expectedUid = android.os.Process.myUid() + 100,
            )
            var externalCalls = 0
            inst.runOnMainSync {
                externalProvider.suggest(req) { externalCalls++ }
            }
            inst.waitForIdleSync()
            val (extSeq, extReplyTo) = capturedReplies.last()
            extReplyTo.send(Message.obtain(null, PluginProtocol.MSG_SUGGESTIONS).apply {
                arg1 = extSeq
                data = Bundle().apply {
                    putStringArrayList(PluginProtocol.KEY_TEXTS, arrayListOf("should-reject"))
                    putStringArrayList(PluginProtocol.KEY_KINDS, arrayListOf("COMPLETION"))
                }
            })
            inst.waitForIdleSync()
            assertEquals("External provider must reject sendingUid=-1", 0, externalCalls)
            inst.runOnMainSync { externalProvider.close() }

            // 5. Custom Parcelable inside m.data with classLoader=null is safely handled via runCatching -> emptyList()
            val parcelLatch = CountDownLatch(1)
            var parcelResult: List<Suggestion>? = null
            inst.runOnMainSync {
                provider.suggest(req) { parcelResult = it; parcelLatch.countDown() }
            }
            inst.waitForIdleSync()
            val (seq3, replyTo3) = capturedReplies.last()
            val raw = Parcel.obtain()
            val evilBundle = try {
                val orig = Bundle().apply {
                    putParcelable("gadget", CustomParcelable("boom"))
                    putStringArrayList(PluginProtocol.KEY_TEXTS, arrayListOf("ok"))
                    putStringArrayList(PluginProtocol.KEY_KINDS, arrayListOf("COMPLETION"))
                }
                orig.writeToParcel(raw, 0)
                raw.setDataPosition(0)
                Bundle().apply { readFromParcel(raw) }
            } finally {
                raw.recycle()
            }
            replyTo3.send(Message.obtain(null, PluginProtocol.MSG_SUGGESTIONS).apply {
                arg1 = seq3
                data = evilBundle
            })
            assertTrue(parcelLatch.await(5, TimeUnit.SECONDS))
            val actualParcelTexts = parcelResult?.map { it.text }
            assertTrue(
                "BadParcelable with classLoader=null must not crash or instantiate foreign Parcelable (got $actualParcelTexts)",
                actualParcelTexts == emptyList<String>() || actualParcelTexts == listOf("ok"),
            )
        } finally {
            inst.runOnMainSync { provider.close() }
        }
    }

    @Test
    fun commitImageWritesNonceFilesSanitizesMimesAndPrunesExpiredMediaPreservingMollikey() {
        val sharedDir = File(ctx.cacheDir, "shared").apply { mkdirs() }
        val createdFiles = mutableListOf<File>()
        val keepPack = File(sharedDir, "slice-b2-keep-test.mollikey").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
            setLastModified(System.currentTimeMillis() - 10 * 60_000L)
        }
        try {
            var currentInfo: EditorInfo? = EditorInfo().apply {
                EditorInfoCompat.setContentMimeTypes(this, arrayOf("image/\u202Epng", "image/png\n", "*/png"))
            }
            val conn = object : BaseInputConnection(View(ctx), true) {
                override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: Bundle?): Boolean = true
            }
            val editor = AndroidEditor({ conn }, { currentInfo }, { 0 to 0 })
            assertFalse("Hostile MIME patterns must be rejected by acceptsContent", editor.acceptsContent("image/png"))

            val platform = AndroidPlatform(ctx, repo, null, { conn }, { currentInfo })
            val food = Asset("img-food", AssetType.IMAGE, "image/png", "builtin/food.png")
            try {
                assertFalse("commitImage must reject hostile MIME patterns", platform.commitImage(food))

                currentInfo = EditorInfo().apply {
                    EditorInfoCompat.setContentMimeTypes(this, arrayOf("image/*", "image/\u202Epng"))
                }
                assertTrue(editor.acceptsContent("image/png"))

                val before = sharedDir.listFiles()?.toSet().orEmpty()
                assertTrue(platform.commitImage(food))
                assertTrue(platform.commitImage(food))
                val after = sharedDir.listFiles()?.toSet().orEmpty() - before
                createdFiles += after
                assertEquals("Two commits must create two distinct immutable nonce files", 2, after.size)
                val namePattern = Regex("""^img-food_[0-9a-f]{12}_[0-9a-f]{12}\.png$""")
                assertTrue("Filenames must match safeId_sha12_nonce.ext: ${after.map { it.name }}", after.all { namePattern.matches(it.name) })

                // Fresh files (< 5 min) must NOT be pruned now; only any pre-existing expired files may be cleaned.
                val now = System.currentTimeMillis()
                val preExistingExpired = before.count {
                    !it.name.endsWith(".mollikey", ignoreCase = true) && it.isFile && now - it.lastModified() >= AndroidPlatform.SHARED_MEDIA_TTL_MS
                }
                assertEquals(preExistingExpired, platform.pruneSharedMedia(nowMs = now))
                assertTrue(after.all { it.exists() })
                assertTrue("Share input .mollikey must be preserved", keepPack.exists())

                // Past 5 min TTL: image files are evicted while .mollikey stays.
                val evicted = platform.pruneSharedMedia(nowMs = now + AndroidPlatform.SHARED_MEDIA_TTL_MS + 1_000L)
                assertTrue("Expired shared media must be evicted", evicted >= 2)
                assertTrue(after.none { it.exists() })
                assertTrue("Share input .mollikey must remain preserved past TTL", keepPack.exists())

                // Throwing InputConnection.commitContent must fail closed and clean up the created file.
                val throwingConn = object : BaseInputConnection(View(ctx), true) {
                    override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: Bundle?): Boolean {
                        throw RuntimeException("dead host input connection")
                    }
                }
                val throwingPlatform = AndroidPlatform(ctx, repo, null, { throwingConn }, { currentInfo })
                try {
                    val beforeFail = sharedDir.listFiles()?.toSet().orEmpty()
                    assertFalse(throwingPlatform.commitImage(food))
                    val afterFail = sharedDir.listFiles()?.toSet().orEmpty() - beforeFail
                    assertTrue("Failed commitContent must not leak shared media files", afterFail.isEmpty())
                } finally {
                    inst.runOnMainSync { throwingPlatform.destroy() }
                }

                // Uppercase asset MIME type still matches sanitized MIME and preserves lowercase extension.
                val upperFood = Asset("img-food-upper", AssetType.IMAGE, "IMAGE/PNG", "builtin/food.png")
                val beforeUpper = sharedDir.listFiles()?.toSet().orEmpty()
                assertTrue(platform.commitImage(upperFood))
                val afterUpper = sharedDir.listFiles()?.toSet().orEmpty() - beforeUpper
                createdFiles += afterUpper
                assertEquals(1, afterUpper.size)
                assertTrue(afterUpper.single().name.endsWith(".png"))
            } finally {
                inst.runOnMainSync { platform.destroy() }
            }
        } finally {
            keepPack.delete()
            createdFiles.forEach { it.delete() }
        }
    }

    @Test
    fun androidFilesystemRefusesSymlinksInWordStoreAndAssetStore() {
        val sandbox = File(ctx.cacheDir, "slice-b2-symlink-test").apply { deleteRecursively(); mkdirs() }
        try {
            val secret = File(sandbox, "outside-secret.txt").apply { writeText("secret\t99\n") }
            val wordsRoot = File(sandbox, "words").apply { mkdirs() }
            val mineDir = File(wordsRoot, "mine").apply { mkdirs() }
            Files.createSymbolicLink(File(mineDir, "en.txt").toPath(), secret.toPath())

            val words = WordStore(wordsRoot)
            var mineThrown = false
            try {
                words.mine("en")
            } catch (_: IOException) {
                mineThrown = true
            }
            assertTrue("WordStore.mine must refuse symlink on Android", mineThrown)

            val assetsRoot = File(sandbox, "assets").apply { mkdirs() }
            val userDir = File(assetsRoot, "user").apply { mkdirs() }
            Files.createSymbolicLink(File(userDir, "deadbeef01.png").toPath(), secret.toPath())
            val assetStore = DirectoryAssetStore(assetsRoot)
            assertNull("DirectoryAssetStore.read must refuse symlink on Android", assetStore.read("user/deadbeef01.png"))
        } finally {
            sandbox.deleteRecursively()
        }
    }
}
