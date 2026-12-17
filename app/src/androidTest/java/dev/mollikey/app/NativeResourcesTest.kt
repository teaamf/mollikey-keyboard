package dev.mollikey.app

import android.content.ContentValues
import android.net.Uri
import android.text.InputType
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mollikey.app.bridge.AndroidPersonalWords
import dev.mollikey.app.ime.AndroidEditor
import dev.mollikey.core.bridge.Capability
import dev.mollikey.core.bridge.SuggestionRequest
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.model.Asset
import dev.mollikey.core.model.Trigger
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.runtime.PlatformPort
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Test
import org.junit.Assume
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeResourcesTest {
    @get:org.junit.Rule val clipboardSafety = DeviceClipboardSafety()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val uri = Uri.parse("content://${context.packageName}.testwords/words")

    @Test fun personalVocabularyUsesAppUidAndInvalidatesChangesWithoutWritingItsOwnCopies() {
        val resolver = context.contentResolver
        val provider = AndroidPersonalWords(context, uri)
        fun request() = buildList { provider.suggest(SuggestionRequest("mollifi", null, "en-GB", 3, setOf(Capability.COMPLETION))) { addAll(it.map { s -> s.text }) } }
        fun add(word: String, locale: String? = "en_GB") { resolver.insert(uri, ContentValues().apply {
            put("word", word); put("frequency", 0); put("locale", locale)
        }); inst.waitForIdleSync() }
        fun awaitWords(expected: Set<String>, language: String = "en-GB", prefix: String = "mollifi") {
            val deadline = android.os.SystemClock.uptimeMillis() + 3000
            while (android.os.SystemClock.uptimeMillis() < deadline) {
                var offered = emptyList<String>()
                provider.suggest(SuggestionRequest(prefix, null, language, 3)) { offered = it.map { s -> s.text } }
                if (offered.toSet() == expected) return
                // Content-observer delivery is asynchronous. A load invalidated during a query may return no result.
                inst.waitForIdleSync(); android.os.SystemClock.sleep(10)
            }
            fail("personal words did not settle: ${provider.status}; locale keys=${TestPersonalWordsProvider.lastLocales}")
        }
        try {
            TestPersonalWordsProvider.mode = "ok"; resolver.delete(uri, null, null)
            add("mollifixture"); add("mollifrench", "fr")
            assertEquals(listOf("mollifixture"), request()); assertTrue(TestPersonalWordsProvider.closes > 0)
            resolver.delete(uri, null, null); add("mollifinal", null)
            awaitWords(setOf("mollifinal"))
            provider.close(); TestPersonalWordsProvider.mode = "denied"
            assertTrue(request().isEmpty()); assertTrue(provider.status.contains("did not allow"))
            provider.close(); TestPersonalWordsProvider.mode = "null"
            assertTrue(request().isEmpty()); assertTrue(provider.status.contains("unavailable"))
            provider.close(); TestPersonalWordsProvider.mode = "ok"; resolver.delete(uri, null, null); inst.waitForIdleSync()
            assertTrue(request().isEmpty()); assertTrue(provider.status.contains("No personal words"))
            add("mollitraditional", "zh_TW"); add("molliscript", "zh_TW_#Hant")
            assertTrue("regional parent query key", "zh_TW" in dev.mollikey.core.bridge.PersonalWords.queryLocales("zh-Hant-TW"))
            assertTrue("regional parent matcher", dev.mollikey.core.bridge.PersonalWords.localeMatches("zh_TW", "zh-Hant-TW"))
            assertTrue("legacy script matcher", dev.mollikey.core.bridge.PersonalWords.localeMatches("zh_TW_#Hant", "zh-Hant-TW"))
            awaitWords(setOf("mollitraditional", "molliscript"), "zh-Hant-TW", "molli")
            provider.close()
            TestPersonalWordsProvider.beforeReturn = {
                resolver.update(uri, ContentValues().apply { put("word", "mollilatest"); put("locale", "zh_TW") }, null, null)
                val end = android.os.SystemClock.uptimeMillis() + 2000
                while (!provider.status.startsWith("Personal words changed") && android.os.SystemClock.uptimeMillis() < end)
                    android.os.SystemClock.sleep(5)
                assertTrue("invalidation delivered while old rows are still in flight", provider.status.startsWith("Personal words changed"))
            }
            var stale = false
            provider.suggest(SuggestionRequest("molli", null, "zh-Hant-TW", 3)) { stale = it.any { s -> s.text in setOf("mollitraditional", "molliscript") } }
            assertFalse("an invalidated snapshot must never publish its old words", stale)
            awaitWords(setOf("mollilatest"), "zh-Hant-TW", "molli")
        } finally { provider.close(); TestPersonalWordsProvider.beforeReturn = null; TestPersonalWordsProvider.mode = "ok"; resolver.delete(uri, null, null) }
    }

    @Test fun androidEditorAsksHostCapsOnlyForEligibleFields() {
        var calls = 0; var answer = 0
        val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        val connection = object : BaseInputConnection(View(context), true) {
            override fun getCursorCapsMode(reqModes: Int): Int { calls++; assertEquals(InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, reqModes); return answer }
        }
        val editor = AndroidEditor({ connection }, { info }, { 0 to 0 })
        assertEquals(false, editor.sentenceCapsAtCursor()); answer = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        assertEquals(true, editor.sentenceCapsAtCursor())
        // TextUtils can return CAP_MODE_WORDS for an empty field even when only SENTENCES was requested.
        answer = android.text.TextUtils.CAP_MODE_WORDS
        assertEquals(true, editor.sentenceCapsAtCursor())
        info.initialSelStart = 0; info.initialSelEnd = 0; info.initialCapsMode = android.text.TextUtils.CAP_MODE_WORDS
        val initial = AndroidEditor({ connection }, { info }, { 0 to 0 })
        val queried = calls; assertEquals(true, initial.sentenceCapsAtCursor()); assertEquals(queried, calls)
        val beforePrivate = calls
        info.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        assertNull(editor.sentenceCapsAtCursor()); assertEquals(beforePrivate, calls)
        info.imeOptions = 0; info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        assertNull(editor.sentenceCapsAtCursor()); assertEquals(beforePrivate, calls)
        info.inputType = InputType.TYPE_CLASS_TEXT
        assertNull(editor.sentenceCapsAtCursor()); assertEquals(beforePrivate, calls)
    }

    @Test fun androidEditorKeepsPreEditAcrossARefusedOrMissingConnection() {
        val bundle = (Compiler.compile(Templates.workspace()) as CompileResult.Ok).bundle
        val verify: () -> Unit = {
            val field = EditText(context).apply { inputType = InputType.TYPE_CLASS_TEXT }
            val info = EditorInfo()
            val target = checkNotNull(field.onCreateInputConnection(info))
            val attempts = mutableListOf<String>()
            var accept = false
            val connection = object : InputConnectionWrapper(target, false) {
                override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                    attempts += text.toString()
                    return accept && super.commitText(text, newCursorPosition)
                }
            }
            var current: InputConnection? = connection
            val editor = AndroidEditor({ current }, { info }, { field.selectionStart to field.selectionEnd })
            val platform = object : PlatformPort {
                override fun playAudio(asset: Asset) = false
                override fun speak(text: String, languageTag: String?) = false
                override fun commitImage(asset: Asset) = false
                override fun switchToNextInputMethod() = false
                override fun notice(message: String) = Unit
            }
            val session = KeyboardSession(bundle, "chinese-pinyin", editor, platform)
            fun tap(label: String) {
                val key = session.activeGroup.keys.single {
                    val presentation = session.face(it).presentation
                    presentation.text == label || presentation.contentDescription == label
                }
                assertTrue(session.trigger(key, Trigger.TAP))
            }
            fun verifyPreEdit() {
                assertEquals("ni", session.engine.composing)
                assertEquals("ni", field.text.toString())
                assertEquals(0, BaseInputConnection.getComposingSpanStart(field.text))
                assertEquals(2, BaseInputConnection.getComposingSpanEnd(field.text))
            }

            tap("n"); tap("i")
            verifyPreEdit()
            val preferred = session.engine.candidates.first()
            tap("Space")
            assertEquals(listOf(preferred), attempts)
            verifyPreEdit()

            current = null
            tap("Space")
            assertEquals(listOf(preferred), attempts)
            verifyPreEdit()

            current = connection
            accept = true
            tap("Space")
            assertEquals(listOf(preferred, preferred), attempts)
            assertEquals(preferred, field.text.toString())
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(field.text))
            assertEquals("", session.engine.composing)
        }
        var result: Result<Unit>? = null
        inst.runOnMainSync { result = runCatching(verify) }
        checkNotNull(result).getOrThrow()
    }

    @Test fun publicPersonalDictionaryCanSupplyAnOwnedFixtureWhenAndroidAllowsIt() {
        val resolver = context.contentResolver
        val words = android.provider.UserDictionary.Words.CONTENT_URI
        val fixture = "mollikeyfixture${android.os.SystemClock.uptimeMillis()}"
        val created = try { resolver.insert(words, ContentValues().apply {
            put("word", fixture); put("frequency", 0); put("locale", "en_GB"); put("appid", 0)
        }) } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }
        // Absence/denial is a device qualification gap, not a fake passing dictionary assertion.
        Assume.assumeNotNull(created)
        val provider = AndroidPersonalWords(context)
        try {
            var matched = false
            provider.suggest(SuggestionRequest("mollikeyfixture", null, "en-GB", 3, setOf(Capability.COMPLETION))) {
                matched = it.any { s -> s.text == fixture }
            }
            assertTrue("owned personal-word fixture must reach local matching from MolliKey's UID", matched)
        } finally { provider.close(); resolver.delete(created!!, null, null) }
    }

    @Test fun authoredLocalVocabularyProfileKeepsDispatchOffTheUiThread() {
        val lexicon = dev.mollikey.core.bridge.Lexicon((0 until 20_000).associate { i ->
            var n = i
            val suffix = buildString { repeat(4) { append('a' + n % 26); n /= 26 } }
            "molli$suffix" to (i + 1L)
        } + mapOf("waiting" to 30_000L, "hello" to 20_000L, "world" to 10_000L))
        val engine = dev.mollikey.core.bridge.WordEngine({ lexicon })
        val times = mutableListOf<Long>()
        val worker = dev.mollikey.core.bridge.BackgroundSuggestions(engine)
        try {
            repeat(24) { i ->
                val done = java.util.concurrent.CountDownLatch(1)
                val request = when (i % 3) {
                    0 -> SuggestionRequest("waitting", null, "en", 3, setOf(Capability.SPELLING))
                    1 -> SuggestionRequest("hel", null, "en", 3, setOf(Capability.COMPLETION))
                    else -> SuggestionRequest("zzzzzzzzzzzzzz", null, "en", 3, setOf(Capability.SPELLING))
                }
                val start = android.os.SystemClock.elapsedRealtimeNanos()
                inst.runOnMainSync { worker.suggest(request) { answer ->
                    assertFalse("ranking callback must run off the UI thread", android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
                    if (i % 3 == 0) assertTrue("authored typo fixture", answer.any { it.text == "waiting" })
                    if (i % 3 == 1) assertTrue("authored prefix fixture", answer.any { it.text == "hello" })
                    times += (android.os.SystemClock.elapsedRealtimeNanos() - start) / 1_000_000
                    done.countDown()
                } }
                assertTrue("bounded local matching must finish", done.await(10, java.util.concurrent.TimeUnit.SECONDS))
            }
            val sorted = times.sorted()
            inst.sendStatus(0, android.os.Bundle().apply {
                putString("native_profile", "authored-20003-words;24-requests")
                putLong("p50_ms", sorted[sorted.size / 2]); putLong("p95_ms", sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.lastIndex)])
                putLong("max_ms", sorted.last())
            })
        } finally { worker.close() }
    }

    @Test fun sharedWordsRequireAnEnabledKeyboardButNotTheDefaultKeyboard() {
        val manager = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        val ours = "${context.packageName}/.ime.MolliKeyImeService"
        val other = manager.enabledInputMethodList.firstOrNull { it.packageName != context.packageName }
        Assume.assumeNotNull(other)
        fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(command))
            .use { it.readBytes().decodeToString().trim() }
        val previous = shell("settings get secure default_input_method")
        require(Regex("[A-Za-z0-9._/]+").matches(previous) && Regex("[A-Za-z0-9._/]+").matches(other!!.id))
        try {
            shell("ime set ${other.id}")
            assertEquals(other.id, shell("settings get secure default_input_method"))
            publicPersonalDictionaryCanSupplyAnOwnedFixtureWhenAndroidAllowsIt()
            shell("ime disable $ours")
            AndroidPersonalWords(context).use { p ->
                var offered = false
                p.suggest(SuggestionRequest("mollikeyfixture", null, "en-GB", 3)) { offered = it.isNotEmpty() }
                assertFalse(offered); assertTrue(p.status.contains("Enable MolliKey"))
            }
        } finally {
            shell("ime enable $ours"); shell("ime set $previous")
        }
    }

    @Test fun selectedSystemSpellingCanReplyFromMolliKeyUidWithoutChangingProvider() {
        lateinit var provider: dev.mollikey.app.bridge.AndroidSpellCheckerProvider
        inst.runOnMainSync { provider = dev.mollikey.app.bridge.AndroidSpellCheckerProvider(context) }
        try {
            var available = false
            inst.runOnMainSync { available = provider.availability() == dev.mollikey.core.bridge.Availability.Available }
            Assume.assumeTrue("chosen Android spelling service is unavailable", available)
            val done = java.util.concurrent.CountDownLatch(1)
            var count = 0; var intended = false
            inst.runOnMainSync { provider.suggest(SuggestionRequest("teh", null, "en-US", 3, setOf(Capability.SPELLING))) {
                count = it.size; intended = it.any { s -> s.text == "the" }; done.countDown()
            } }
            assertTrue("available chosen service must answer this controlled request", done.await(20, java.util.concurrent.TimeUnit.SECONDS))
            inst.sendStatus(0, android.os.Bundle().apply { putInt("selected_spelling_candidates", count); putBoolean("intended_fixture_present", intended) })
        } finally { inst.runOnMainSync { provider.close() } }
    }

    @Test fun speechDiscoveryClassifiesInstalledVoicesWithoutSpeakingOrDownloading() {
        val services = context.packageManager.queryIntentServices(android.content.Intent(android.speech.tts.TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
        Assume.assumeTrue("no visible speech engine", services.isNotEmpty())
        var initialized = 0
        for (name in listOf<String?>(null) + services.map { it.serviceInfo.packageName }.distinct()) {
            val ready = java.util.concurrent.CountDownLatch(1); var success = false
            lateinit var engine: android.speech.tts.TextToSpeech
            inst.runOnMainSync { engine = android.speech.tts.TextToSpeech(context, { success = it == android.speech.tts.TextToSpeech.SUCCESS; ready.countDown() }, name) }
            try {
                assertTrue("speech initialization finishes", ready.await(20, java.util.concurrent.TimeUnit.SECONDS))
                if (success) {
                    initialized++
                    val voices = engine.voices.orEmpty()
                    val offline = voices.count { !it.isNetworkConnectionRequired && android.speech.tts.TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
                    inst.sendStatus(0, android.os.Bundle().apply {
                        putString("speech_probe_engine", name ?: "system-default")
                        putInt("visible_speech_services", services.size); putInt("declared_offline_installed_voices", offline)
                    })
                }
                // An explicit constructor engine tests an alternative without changing Android's selected engine.
                // Zero voices is a valid device state, never an audible-success assertion.
            } finally { inst.runOnMainSync { engine.shutdown() } }
        }
        Assume.assumeTrue("no speech engine initialized", initialized > 0)
    }

    @Test @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    fun defaultTextClassifierCanBeQualifiedWithAnAuthoredFixture() {
        val manager = context.getSystemService(android.view.textclassifier.TextClassificationManager::class.java)
        val classifier = manager.createTextClassificationSession(android.view.textclassifier.TextClassificationContext.Builder(
            context.packageName, android.view.textclassifier.TextClassifier.WIDGET_TYPE_EDITTEXT).build())
        try {
            val start = android.os.SystemClock.elapsedRealtime()
            val answer = classifier.detectLanguage(android.view.textclassifier.TextLanguage.Request.Builder("This is an English test sentence.").build())
            inst.sendStatus(0, android.os.Bundle().apply {
                putInt("classifier_language_count", answer.localeHypothesisCount)
                putBoolean("classifier_top_english", answer.localeHypothesisCount > 0 && answer.getLocale(0).language == "en")
                putLong("classifier_fixture_ms", android.os.SystemClock.elapsedRealtime() - start)
            })
        } finally { classifier.destroy() }
    }
}
