package dev.mollikey.app

import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mollikey.app.bridge.AndroidSpellCheckerProvider
import dev.mollikey.core.bridge.*
import dev.mollikey.core.model.EditorActionKind
import dev.mollikey.core.runtime.EditorPort
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * D48 steps 3–4: the Android spell checker behind the Bridge contract, through the real TextServicesManager.
 * Fixed answers come from the debug-only TestSpellCheckerService (selected in Android settings for the test, exactly as
 * a person would select a spell checker); the phone's own spell checker (Gboard's on the emulator: another app) shows
 * the behaviour of a real service. The session lifecycle: answers, words it knows, replaced requests, field switches,
 * closing and reopening, a killed service, spell checking turned off. No fallback anywhere.
 */
@RunWith(AndroidJUnit4::class)
class SpellCheckerBridgeTest {
    @get:org.junit.Rule val clipboardSafety = DeviceClipboardSafety()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val plain = FieldContext(sensitive = false, languageTag = "en-US")
    private val testService = "dev.mollikey.app/.TestSpellCheckerService"   // the id exactly as Android lists it
    private lateinit var provider: AndroidSpellCheckerProvider
    private lateinit var bridges: Bridges
    private var enabledSetting = "null"
    private var selectedSetting = "null"
    private var subtypeSetting = "null"

    private fun shell(cmd: String): String =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(cmd)).use { it.readBytes().decodeToString() }
    private fun <T> main(block: () -> T): T { var r: Result<T>? = null; inst.runOnMainSync { r = runCatching(block) }; return r!!.getOrThrow() }
    private fun restore(key: String, value: String) { if (value == "null") shell("settings delete secure $key") else shell("settings put secure $key $value") }

    /** Use [service] as the phone's spell checker, as a person would choose it in Android settings. */
    private fun select(service: String) {
        main { provider.close() }
        shell("settings put secure selected_spell_checker $service")
        shell("settings put secure selected_spell_checker_subtype 0")
    }

    /** What [bridges] delivers for [text], waiting up to [ms] (null: nothing came). */
    private fun ask(text: String, ms: Long = 8000, field: FieldContext = plain): Proposals? {
        var got: Proposals? = null
        main { bridges.suggest(field, text) { got = it } }
        val end = SystemClock.uptimeMillis() + ms
        while (got == null && SystemClock.uptimeMillis() < end) SystemClock.sleep(50)
        return got
    }

    @Before fun setUp() {
        subtypeSetting = shell("settings get secure selected_spell_checker_subtype").trim()
        enabledSetting = shell("settings get secure spell_checker_enabled").trim()
        selectedSetting = shell("settings get secure selected_spell_checker").trim()
        shell("settings put secure spell_checker_enabled 1")
        provider = main { AndroidSpellCheckerProvider(inst.targetContext) }
        bridges = Bridges(listOf(provider), BridgeSettings().with(Capability.SPELLING, BridgeSettings.Choice(true, AndroidSpellCheckerProvider.ID)))
        select(testService)
        // The test service is part of the debug build: if it isn't usable, that is a failure, not a reason to skip.
        assertEquals("the test spell checker is selected and usable", Availability.Available, main { provider.availability() })
    }

    @After fun tearDown() {
        main { provider.close() }
        restore("selected_spell_checker", selectedSetting); restore("spell_checker_enabled", enabledSetting)
        restore("selected_spell_checker_subtype", subtypeSetting)
    }

    @Test fun itsDescriptionNamesWhoGetsTheWordAndPromisesNothingItCantKeep() {
        val use = main { provider.info.dataUse }
        assertTrue(use.leavesMolliKey); assertEquals(Disclosure.UP_TO_PROVIDER, use.network); assertEquals(Disclosure.UP_TO_PROVIDER, use.keeps)
        assertFalse(use.staysInMolliKey)
        assertEquals("it is given the word being checked, nothing more", setOf(ContextNeed.CURRENT_WORD), use.needs)
        if (Build.VERSION.SDK_INT >= 31) assertEquals("the spell checker “MolliKey test spell checker” chosen in Android settings", use.recipient)
        assertEquals("never on by default", BridgeSettings.Choice(false, null), BridgeSettings.defaults(listOf(provider)).choices[Capability.SPELLING])
    }

    @Test fun aMisspellingGetsCorrectionsThatCarryTheirEdit() {
        val p = ask("I saw teh")
        assertEquals(listOf("the", "ten"), p?.items?.map { it.text })
        assertEquals(Suggestion.Edit.ReplaceWord("teh", "the"), p!!.items[0].edit)
        assertTrue(p.items.all { it.kind == Suggestion.Kind.CORRECTION })
        // Accepting it is the Bridge's edit, not the strip's.
        val f = Field("I saw teh"); assertTrue(main { bridges.accept(f, p, 0) }); assertEquals("I saw the ", f.text)
        assertEquals("a word it knows: nothing to propose", emptyList<Suggestion>(), ask("the house")?.items)
        assertNull("nothing typed yet: a spell checker isn't asked", ask("hello ", 2000))
    }

    @Test fun aRefusedLocaleDoesNotDisableLaterSupportedSpellingRequests() {
        val expected = listOf("the", "ten")
        assertEquals(expected, ask("teh")?.items?.map { it.text })
        val unsupported = FieldContext(sensitive = false, languageTag = "zz-ZZ")
        val refused = ask("teh", 2_000, unsupported)
        assertEquals("The unmatched locale produces no proposals", emptyList<Suggestion>(), refused?.items)

        val sameOpenRoute = main { bridges.route(Capability.SPELLING, plain) }
        val sameOpen = ask("teh", 2_500)?.items?.map { it.text }
        main { provider.close() }
        val reopenedRoute = main { bridges.route(Capability.SPELLING, plain) }
        val reopened = ask("teh", 2_500)?.items?.map { it.text }
        assertEquals("English routes before and after reopening: $sameOpenRoute, $reopenedRoute",
            listOf(expected, expected), listOf(sameOpen, reopened))
    }

    /** The service's verdict decides what is shown: not a typo, or "don't show a list", means no chips. */
    @Test fun theServicesOwnFlagsAreRespected() {
        assertEquals("a typo whose list the service says not to show", emptyList<Suggestion>(), ask("say nochips")?.items)
        assertEquals("suggestions without calling it a typo", emptyList<Suggestion>(), ask("say unsure")?.items)
        assertEquals(listOf("word"), ask("say wrod")?.items?.map { it.text })
    }

    /** A stalled service gets one fresh session; if that stalls too it is given up on, until the keyboard reopens. */
    @Test fun aServiceThatStopsAnsweringIsGivenUpOnAfterOneFreshStart() {
        assertNull(ask("hangteh", 2500))                          // stalls
        assertNull("the fresh session stalls too", ask("hangwrod", 2500))
        assertEquals("the request that finds the second stall gives up, answering nothing", emptyList<Suggestion>(), ask("teh", 1500)?.items)
        assertNull("from then on it isn't asked at all", ask("teh", 1500))
        assertEquals(Route.Off(Route.Why.UNAVAILABLE, "The spell checker stopped answering. It is tried again when the keyboard next opens."),
            main { bridges.route(Capability.SPELLING, plain) })
        main { provider.close() }   // the keyboard closed and opened again
        assertEquals(listOf("the", "ten"), ask("teh", 8000)?.items?.map { it.text })
    }

    @Test fun onlyTheLatestRequestIsAnswered() {
        val answers = mutableListOf<Proposals>()
        main {
            bridges.suggest(plain, "slowteh") { answers += it }   // answers after 1.5 s
            bridges.suggest(plain, "wrod") { answers += it }
        }
        SystemClock.sleep(TestSpellCheckerService.SLOW_MS + 2000)
        assertEquals("one answer, for the second request: $answers", listOf(listOf("word")), answers.map { a -> a.items.map { it.text } })
    }

    @Test fun aFieldSwitchDropsTheAnswerAndRefusesOldProposals() {
        var late: Proposals? = null
        main { bridges.suggest(plain, "slowteh") { late = it }; bridges.fieldChanged() }
        SystemClock.sleep(TestSpellCheckerService.SLOW_MS + 2000)
        assertNull("an answer for field A never reaches field B", late)
        val fromA = ask("teh")!!
        main { bridges.fieldChanged() }
        val b = Field("in B teh")
        assertFalse("the same word in field B, but these proposals were made for A", main { bridges.accept(b, fromA, 0) })
        assertEquals("in B teh", b.text)
        assertEquals("field B gets its own", listOf("the", "ten"), ask("in B teh")?.items?.map { it.text })
    }

    @Test fun closingAndReopeningLikeTheKeyboardHidingAndShowing() {
        assertNotNull(ask("teh"))
        repeat(3) { main { provider.close() }; assertEquals("answers again after close #$it", listOf("word"), ask("wrod")?.items?.map { s -> s.text }) }
        var late: Proposals? = null
        main { bridges.suggest(plain, "slowteh") { late = it }; provider.close() }
        SystemClock.sleep(TestSpellCheckerService.SLOW_MS + 2000)
        assertNull("closed with a request in flight: nothing arrives for it", late)
    }

    @Test fun spellCheckingTurnedOffMeansOffNoSubstitute() {
        assumeTrue("Android 12 reports the setting", Build.VERSION.SDK_INT >= 31)
        shell("settings put secure spell_checker_enabled 0")
        val words = WordListSuggestions(listOf("tehran"))
        val b = Bridges(listOf(provider, words), BridgeSettings().with(Capability.SPELLING, BridgeSettings.Choice(true, AndroidSpellCheckerProvider.ID)))
        assertEquals(Route.Off(Route.Why.NEEDS_SETUP, "Turn on the spell checker in Android settings"), main { b.route(Capability.SPELLING, plain) })
        var got: Proposals? = null
        main { b.suggest(plain, "teh") { got = it } }; SystemClock.sleep(1500)
        assertNull("the local provider was not used instead", got)
        shell("settings put secure spell_checker_enabled 1")
        assertEquals(Availability.Available, main { provider.availability() })
    }

    @Test fun aSensitiveFieldNeverReachesTheSpellChecker() {
        assertNull(ask("my secret teh", 2500, FieldContext(sensitive = true, languageTag = "en-US")))
    }

    /** The phone's own spell checker, another app: it answers, and a killed service is replaced by a new session. */
    @Test fun thePhonesOwnSpellCheckerAnswersAndSurvivesBeingKilled() {
        assumeTrue("the phone has its own spell checker", selectedSetting != "null" && selectedSetting != testService)
        select(selectedSetting)
        assertNotNull("an answer (whatever it knows; a cold start of the service can be slow)", ask("teh", 20000))
        shell("am force-stop ${selectedSetting.substringBefore('/')}")
        ask("wrod", 3000)   // may go to the dead session and stall
        assertNotNull("answers after the service was killed", ask("teh", 10000) ?: ask("teh", 10000))
    }

    private class Field(var text: String) : EditorPort {
        override fun commitText(text: String): Boolean { this.text += text; return true }
        override fun setComposingText(text: String) {}
        override fun finishComposingText() {}
        override fun textBeforeCursor(maxChars: Int) = text.takeLast(maxChars)
        override fun hasSelection() = false
        override fun deleteSelection() {}
        override fun deleteBefore(utf16Units: Int) { text = text.dropLast(utf16Units) }
        override fun performAction(action: EditorActionKind) = false
        override val isMultiLine = false
        override val isSensitive = false
    }
}
