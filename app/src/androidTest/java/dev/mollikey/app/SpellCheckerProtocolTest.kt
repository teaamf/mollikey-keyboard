package dev.mollikey.app

import android.os.Bundle
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.mollikey.app.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Selected-provider diagnostic. Only authored fixture packets and numeric protocol metadata; no suggestion text. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 31)
class SpellCheckerProtocolTest {
    @get:Rule val clipboardSafety = DeviceClipboardSafety()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private val manager get() = context.getSystemService(TextServicesManager::class.java)
    private fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(command))
        .use { it.readBytes().decodeToString().trim() }
    private fun restore(key: String, value: String) {
        if (value == "null") shell("settings delete secure $key") else shell("settings put secure $key $value")
    }

    @Test fun selectedWordAndSentenceCallbacksRetainTheirRequestIdentity() {
        assumeTrue("selected spell checker is enabled", manager.isSpellCheckerEnabled && manager.currentSpellCheckerInfo != null)
        val original = shell("settings get secure selected_spell_checker")
        val subtype = shell("settings get secure selected_spell_checker_subtype")
        val requested = InstrumentationRegistry.getArguments().getString("protocolService")
        if (requested != null) {
            require(Regex("[A-Za-z0-9._/]+").matches(requested) && '/' in requested)
            shell("settings put secure selected_spell_checker $requested")
            shell("settings put secure selected_spell_checker_subtype 0")
        }
        try {
            if (requested != null) {
                val end = android.os.SystemClock.uptimeMillis() + 10000
                while (manager.currentSpellCheckerInfo?.id != requested && android.os.SystemClock.uptimeMillis() < end) android.os.SystemClock.sleep(50)
                assertTrue("Android selected the requested installed service", manager.currentSpellCheckerInfo?.id == requested)
            }
            assumeTrue("inspect a device provider, not the debug fixture", manager.currentSpellCheckerInfo!!.packageName != context.packageName)
            ActivityScenario.launch(MainActivity::class.java).use {
                val selected = manager.currentSpellCheckerInfo!!.id
                val word = request(sentence = false)
                val sentence = request(sentence = true)
                val adapter = adapterRequest()
                val result = JSONObject().put("selectedBefore", selected).put("selectedAfter", manager.currentSpellCheckerInfo?.id)
                    .put("originalSelected", original)
                    .put("foregroundActivity", true).put("authoredFixtureOnly", true).put("word", word).put("sentence", sentence).put("adapter", adapter)
                File(context.filesDir, "diagnostics/spelling-protocol.json").also { f -> f.parentFile!!.mkdirs(); f.writeText(result.toString(2)) }
                inst.sendStatus(0, Bundle().apply {
                    putBoolean("word_callback", word.getBoolean("callback")); putInt("word_matching_records", word.getInt("matchingRecords"))
                    putBoolean("sentence_callback", sentence.getBoolean("callback")); putInt("sentence_matching_records", sentence.getInt("matchingRecords"))
                    putBoolean("adapter_callback", adapter.getBoolean("callback")); putInt("adapter_candidates", adapter.getInt("candidateCount"))
                })
                assertTrue("The shipping word protocol received no matching reply; inspect numeric diagnostic metadata",
                    word.getBoolean("callback") && word.getInt("matchingRecords") > 0)
                assertTrue("The public sentence protocol received no matching reply",
                    sentence.getBoolean("callback") && sentence.getInt("matchingRecords") > 0)
                assertTrue("The shipping adapter received no reply", adapter.getBoolean("callback"))
                assertTrue("The selected service changed during the requests", manager.currentSpellCheckerInfo?.id == selected)
            }
        } finally {
            if (requested != null) { restore("selected_spell_checker", original); restore("selected_spell_checker_subtype", subtype) }
        }
    }

    private fun adapterRequest(): JSONObject {
        lateinit var provider: dev.mollikey.app.bridge.AndroidSpellCheckerProvider
        val done = CountDownLatch(1)
        var available = false; var count = 0; var intended = false
        inst.runOnMainSync {
            provider = dev.mollikey.app.bridge.AndroidSpellCheckerProvider(context)
            available = provider.availability() == dev.mollikey.core.bridge.Availability.Available
            if (available) provider.suggest(dev.mollikey.core.bridge.SuggestionRequest("teh", null, "en-US", 3,
                setOf(dev.mollikey.core.bridge.Capability.SPELLING))) { list -> count = list.size; intended = list.any { it.text == "the" }; done.countDown() }
        }
        val callback = available && done.await(20, TimeUnit.SECONDS)
        inst.runOnMainSync { provider.close() }
        return JSONObject().put("advertisedAvailable", available).put("callback", callback).put("candidateCount", count).put("intendedFixture", intended)
    }

    @Suppress("DEPRECATION") // Compare the shipping word API with the public sentence API; this is not a replacement policy.
    private fun request(sentence: Boolean): JSONObject {
        val done = CountDownLatch(1)
        val events = JSONArray()
        var matching = 0
        var session: SpellCheckerSession? = null
        var service: String? = null
        val cookie = 0x4d4b
        val sequence = 1
        fun metadata(info: SuggestionsInfo): JSONObject {
            if (info.cookie == cookie && info.sequence == sequence) matching++
            return JSONObject().put("cookie", info.cookie).put("sequence", info.sequence)
                .put("attributes", info.suggestionsAttributes).put("suggestionCount", info.suggestionsCount)
        }
        val listener = object : SpellCheckerSession.SpellCheckerSessionListener {
            override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) {
                val records = JSONArray(); results.orEmpty().take(4).forEach { records.put(metadata(it)) }
                events.put(JSONObject().put("kind", "word").put("nullArray", results == null).put("records", records)); done.countDown()
            }
            override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) {
                val records = JSONArray()
                results.orEmpty().take(4).forEach { s -> for (i in 0 until minOf(s.suggestionsCount, 4)) s.getSuggestionsInfoAt(i)?.let { records.put(metadata(it)) } }
                events.put(JSONObject().put("kind", "sentence").put("nullArray", results == null).put("records", records)); done.countDown()
            }
        }
        inst.runOnMainSync {
            val supported = SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY or SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO or
                SuggestionsInfo.RESULT_ATTR_HAS_RECOMMENDED_SUGGESTIONS or SuggestionsInfo.RESULT_ATTR_DONT_SHOW_UI_FOR_SUGGESTIONS
            session = manager.newSpellCheckerSession(SpellCheckerSession.SpellCheckerSessionParams.Builder()
                .setLocale(Locale.forLanguageTag("en-US")).setShouldReferToSpellCheckerLanguageSettings(false)
                .setSupportedAttributes(supported).build(), ContextCompat.getMainExecutor(context), listener)
            session?.let { s ->
                service = s.spellChecker.id
                val text = TextInfo("teh", cookie, sequence)
                if (sentence) s.getSentenceSuggestions(arrayOf(text), 3) else s.getSuggestions(text, 3)
            }
        }
        val callback = session != null && done.await(20, TimeUnit.SECONDS)
        lateinit var snapshot: JSONObject
        inst.runOnMainSync {
            val disconnected = session?.isSessionDisconnected ?: true
            session?.close()
            snapshot = JSONObject().put("sessionCreated", session != null).put("service", service).put("callback", callback)
                .put("disconnected", disconnected).put("matchingRecords", matching).put("events", JSONArray(events.toString()))
        }
        return snapshot
    }
}
