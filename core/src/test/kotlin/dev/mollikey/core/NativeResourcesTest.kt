package dev.mollikey.core

import dev.mollikey.core.bridge.*
import dev.mollikey.core.runtime.*
import dev.mollikey.core.model.StateDef
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NativeResourcesTest {
    private fun request(word: String) = SuggestionRequest(word, null, "en-GB", 3)

    @Test fun finalPublicationHopRejectsCancelledAndSupersededReplies() {
        val b = Bridges(listOf(WordListSuggestions(listOf("hello", "help"))))
        var posted: Proposals? = null
        b.suggest(FieldContext(false, "en"), "he") { posted = it }
        val old = posted!!; assertTrue(b.isCurrent(old))
        b.suggest(FieldContext(false, "en"), "hel") {}
        assertFalse("a reply already queued on the UI must expire", b.isCurrent(old))
        b.suggest(FieldContext(false, "en"), "he") { posted = it }; b.cancel()
        assertFalse(b.isCurrent(requireNotNull(posted)))
        b.suggest(FieldContext(false, "en"), "he") { posted = it }; b.fieldChanged()
        assertFalse(b.isCurrent(requireNotNull(posted)))
    }

    @Test fun localWorkerReplacesPendingContextAndSuppressesRunningReply() {
        val started = CountDownLatch(1); val release = CountDownLatch(1); val done = CountDownLatch(1)
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val replies = java.util.Collections.synchronizedList(mutableListOf<String>())
        val source = object : SuggestionProvider {
            override val info = WordListSuggestions(emptyList()).info
            override fun availability() = Availability.Available
            override fun suggest(request: SuggestionRequest, reply: (List<Suggestion>) -> Unit) {
                seen += request.currentWord
                if (request.currentWord == "first") {
                    started.countDown()
                    // A provider can ignore interruption. Even then, replacements occupy only one pending slot.
                    var released = false
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
                    while (!released && System.nanoTime() < deadline) {
                        try { released = release.await(50, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { }
                    }
                    assertTrue(released)
                }
                reply(listOf(Suggestion.completion(request, request.currentWord + "x")))
            }
        }
        BackgroundSuggestions(source).use { worker ->
            worker.suggest(request("first")) { replies += "first" }
            assertTrue(started.await(3, TimeUnit.SECONDS))
            repeat(100) { i -> worker.suggest(request("discard$i")) { replies += "discard" } }
            worker.cancel()
            worker.suggest(request("latest")) { replies += "latest"; done.countDown() }
            release.countDown(); assertTrue(done.await(3, TimeUnit.SECONDS))
            assertEquals(listOf("first", "latest"), seen)
            assertEquals(listOf("latest"), replies)
        }
    }

    @Test fun explicitSharedVocabularyNeverBecomesTheDefaultProvider() {
        val delegate = WordListSuggestions(listOf("hello"))
        val personal = object : SuggestionProvider by delegate { override val info = delegate.info.copy(requiresChoice = true) }
        assertTrue(BridgeSettings.defaults(listOf(personal)).choices.values.none { it.enabled })
    }

    @Test fun personalWordsRespectLocalesBoundsAndZeroCountsWithoutShortcutExpansion() {
        val rows = sequenceOf(PersonalWords.Row("global", 0, null), PersonalWords.Row("colour", 10, "en_GB"),
            PersonalWords.Row("color", 255, "en_US"), PersonalWords.Row("english", 1, "en"),
            PersonalWords.Row("francais", 2, "fr"), PersonalWords.Row("two words", 4, null), PersonalWords.Row("x".repeat(65), 3, null))
        val lex = PersonalWords.lexicon(rows, "en-GB")
        assertEquals(3, lex.size); assertEquals(listOf("global"), lex.complete("glo", 3))
        assertEquals(listOf("colour"), lex.complete("colo", 3)); assertTrue(lex.complete("fra", 3).isEmpty())
        assertEquals(1, PersonalWords.lexicon(rows, null).size)
        assertEquals(1, PersonalWords.lexicon(rows, "en-US").complete("colo", 3).size)
        assertFalse(PersonalWords.localeMatches("en-Latn-GB", "en-Cyrl-GB"))
        val bounded = PersonalWords.lexicon(generateSequence(PersonalWords.Row("same", 1, null)) { it }.take(PersonalWords.MAX_ROWS + 1), "en")
        assertEquals(1, bounded.size)
    }

    @Test fun hostCompletionsKeepIdentityAndExpireAfterReplaceClearOrAccept() {
        val offers = HostCompletions<Any>(); val original = Any(); var committed: Any? = null
        offers.replace(listOf(original)); val click = offers.action(original) { committed = it; true }
        assertTrue(click()); assertSame(original, committed); assertFalse(click())
        offers.replace(listOf(original)); val stale = offers.action(original) { fail("stale completion reached editor"); true }
        offers.replace(listOf(Any())); assertFalse(stale())
        offers.replace(listOf(original)); val hidden = offers.action(original) { fail("hidden completion reached editor"); true }
        offers.clear(); assertFalse(hidden())
    }

    @Test fun localeQueriesReachRegionalParentsAndAndroidLegacyScriptForms() {
        val requested = "zh-Hant-TW"
        for (stored in listOf("zh", "zh_TW", "zh-TW", "zh_Hant", "zh-Hant", "zh_TW_#Hant", "zh-Hant-TW")) {
            assertTrue(PersonalWords.localeMatches(stored, requested))
            assertTrue("eligible stored form must be reachable by the query", stored in PersonalWords.queryLocales(requested))
        }
        assertFalse(PersonalWords.localeMatches("zh_TW_#Hant", "zh-Hans-TW"))
        assertFalse(PersonalWords.localeMatches("zh_TW_#汉字汉字", "zh-Hant-TW"))
        assertTrue(PersonalWords.localeMatches("x-mine", "x-mine"))
        assertFalse(PersonalWords.localeMatches("x-mine", "x-other"))
        assertTrue(PersonalWords.queryLocales(null).isEmpty())
    }

    @Test fun voiceSelectionRejectsNetworkAndMissingDataAndExplainsFallback() {
        fun v(id: String, locale: Locale, network: Boolean = false, installed: Boolean = true) = OfflineVoices.Voice(id, locale, network, installed)
        val voices = listOf(v("network", Locale.UK, true), v("download", Locale.UK, installed = false), v("us", Locale.US), v("gb", Locale.UK))
        assertEquals("gb", OfflineVoices.choose(voices, Locale.UK, Locale.US)!!.voice.id)
        val fallback = OfflineVoices.choose(voices, Locale.FRENCH, Locale.US)!!
        assertTrue(fallback.fallback); assertEquals("us", fallback.voice.id)
        assertNull(OfflineVoices.choose(voices.take(2), Locale.UK, Locale.US))
        assertNull(OfflineVoices.choose(emptyList(), null, Locale.US))
    }

    @Test fun hostCapsAnswerWinsWithoutTextReadAndSensitiveFieldsMakeNoQuery() {
        val defs = mapOf("shift" to StateDef("shift", listOf("off", "on"), "off", sentenceStartValue = "on"))
        var reads = 0; var queries = 0
        fun moment(answer: Boolean?, sensitive: Boolean = false) = Moment({ reads++; ". " }, true, sensitive, false,
            mapOf("shift" to "off"), listOf("shift"), defs, { queries++; answer })
        assertTrue(SentenceCapitals.decide(moment(false)).isEmpty()); assertEquals(0, reads)
        assertEquals(mapOf("shift" to "on"), SentenceCapitals.decide(moment(true))); assertEquals(0, reads)
        assertEquals(mapOf("shift" to "on"), SentenceCapitals.decide(moment(null))); assertEquals(1, reads)
        val before = queries; assertTrue(SentenceCapitals.decide(moment(true, true)).isEmpty()); assertEquals(before, queries)
    }
}
