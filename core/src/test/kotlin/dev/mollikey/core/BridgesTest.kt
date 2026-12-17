package dev.mollikey.core

import dev.mollikey.core.bridge.*
import dev.mollikey.core.bridge.Capability.*
import dev.mollikey.core.model.EditorActionKind
import dev.mollikey.core.runtime.EditorPort
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** D48: the Bridge foundation's rules, with fake providers standing in for the phone's services. */
class BridgesTest {
    private val plain = FieldContext(sensitive = false, languageTag = "en")
    private val both = setOf(ContextNeed.CURRENT_WORD, ContextNeed.PREVIOUS_WORD)

    /** A provider that records what it was asked and answers when told to (or at once). */
    private class Fake(id: String, kind: ImplementationKind, use: DataUse, caps: Set<Capability> = setOf(COMPLETION),
                       var available: Availability = Availability.Available,
                       val answer: (SuggestionRequest) -> List<Suggestion> = { r -> listOf(Suggestion.completion(r, r.currentWord + "x")) },
                       val holdReplies: Boolean = false) : SuggestionProvider {
        override val info = ProviderInfo(id, id, caps, kind, use)
        val asked = mutableListOf<SuggestionRequest>()
        val held = mutableListOf<() -> Unit>()
        var cancels = 0
        override fun availability() = available
        override fun suggest(request: SuggestionRequest, reply: (List<Suggestion>) -> Unit) {
            asked += request
            if (holdReplies) held += { reply(answer(request)) } else reply(answer(request))
        }
        override fun cancel() { cancels++ }
    }

    /** A text field: the text and a cursor at its end. */
    private class Field(var text: String, var selection: Boolean = false) : EditorPort {
        override fun commitText(text: String): Boolean { this.text += text; return true }
        override fun setComposingText(text: String) {}
        override fun finishComposingText() {}
        override fun textBeforeCursor(maxChars: Int) = text.takeLast(maxChars)
        override fun hasSelection() = selection
        override fun deleteSelection() {}
        override fun deleteBefore(utf16Units: Int) { text = text.dropLast(utf16Units) }
        override fun performAction(action: EditorActionKind) = false
        override val isMultiLine = false
        override val isSensitive = false
    }

    private val local = DataUse("MolliKey", both, leavesMolliKey = false, network = Disclosure.NO, keeps = Disclosure.NO)
    private val system = DataUse("the spell checker chosen in Android settings", setOf(ContextNeed.CURRENT_WORD), leavesMolliKey = true,
        network = Disclosure.UP_TO_PROVIDER, keeps = Disclosure.UP_TO_PROVIDER)
    private fun choose(vararg c: Pair<Capability, String>) = c.fold(BridgeSettings()) { s, (cap, id) -> s.with(cap, BridgeSettings.Choice(true, id)) }

    @Test fun onlyWhatStaysInMolliKeyIsOnByDefault() {
        val words = Fake("words", ImplementationKind.MOLLIKEY, local)
        val phone = Fake("phone", ImplementationKind.PLATFORM, system, caps = setOf(SPELLING))
        val d = BridgeSettings.defaults(listOf(phone, words))
        assertEquals(BridgeSettings.Choice(true, "words"), d.choices[COMPLETION])
        assertEquals("a service of the phone waits for the person to choose it", BridgeSettings.Choice(false, null), d.choices[SPELLING])
        val keeping = Fake("keeps", ImplementationKind.MOLLIKEY, local.copy(keeps = Disclosure.YES))
        assertEquals(BridgeSettings.Choice(false, null), BridgeSettings.defaults(listOf(keeping)).choices[COMPLETION])
    }

    @Test fun noProviderAtAllInASensitiveField() {
        val words = Fake("words", ImplementationKind.MOLLIKEY, local)
        val b = Bridges(listOf(words))
        var got: Proposals? = null
        val r = b.suggest(FieldContext(sensitive = true, languageTag = "en"), "my pass") { got = it }
        assertEquals(Route.Off(Route.Why.SENSITIVE_FIELD), r[COMPLETION])
        assertTrue("not even a local provider is asked", words.asked.isEmpty()); assertNull(got)
    }

    @Test fun onlyTheChosenProviderIsUsedNeverASubstitute() {
        val words = Fake("words", ImplementationKind.MOLLIKEY, local, caps = setOf(SPELLING, COMPLETION))
        val phone = Fake("phone", ImplementationKind.PLATFORM, system, caps = setOf(SPELLING), available = Availability.NeedsSetup("Turn on the spell checker"))
        val b = Bridges(listOf(words, phone), choose(SPELLING to "phone"))
        assertEquals(Route.Off(Route.Why.NEEDS_SETUP, "Turn on the spell checker"), b.suggest(plain, "hel") { fail("nothing to deliver") }[SPELLING])
        assertTrue("the available local provider was not used instead", words.asked.isEmpty())
        b.settings = choose(SPELLING to "gone")
        assertEquals(Route.Off(Route.Why.PROVIDER_MISSING, "gone"), b.route(SPELLING, plain))
        b.settings = BridgeSettings().with(SPELLING, BridgeSettings.Choice(false, "words"))
        assertEquals(Route.Off(Route.Why.TURNED_OFF), b.route(SPELLING, plain))
        phone.available = Availability.Unavailable("No spell checker on this phone")
        b.settings = choose(SPELLING to "phone")
        assertEquals(Route.Off(Route.Why.UNAVAILABLE, "No spell checker on this phone"), b.route(SPELLING, plain))
        assertEquals("a provider chosen for what it can't do", Route.Off(Route.Why.WRONG_CAPABILITY, "phone"), choose(COMPLETION to "phone").let { Bridges(listOf(phone), it).route(COMPLETION, plain) })
    }

    /** Spelling from the phone and completions from MolliKey together: the person's two choices, not a fallback. */
    @Test fun eachCapabilityHasItsOwnProviderAndTheirProposalsCombine() {
        val phone = Fake("phone", ImplementationKind.PLATFORM, system, caps = setOf(SPELLING), answer = { r -> listOf(Suggestion.correction(r, "hell")) })
        val words = Fake("words", ImplementationKind.MOLLIKEY, local, caps = setOf(COMPLETION, NEXT_WORD), answer = { r ->
            if (r.currentWord.isEmpty()) listOf(Suggestion.nextWord("there")) else listOf(Suggestion.completion(r, "hello"), Suggestion.completion(r, "help")) })
        val b = Bridges(listOf(phone, words), choose(SPELLING to "phone", COMPLETION to "words", NEXT_WORD to "words"))
        var got: Proposals? = null
        b.suggest(plain, "say hel") { got = it }
        assertEquals("corrections first, then completions", listOf("hell", "hello", "help"), got!!.items.map { it.text })
        assertEquals(setOf(SPELLING), phone.asked.single().wanted); assertEquals(setOf(COMPLETION), words.asked.single().wanted)
        // Between words only next words are asked for, and only from their provider.
        b.suggest(plain, "say hello ") { got = it }
        assertEquals(listOf("there"), got.items.map { it.text }); assertEquals(1, phone.asked.size)
        assertEquals(setOf(NEXT_WORD), words.asked.last().wanted)
    }

    @Test fun aProviderGetsOnlyTheContextItDeclared() {
        val phone = Fake("phone", ImplementationKind.PLATFORM, system, caps = setOf(SPELLING))
        val words = Fake("words", ImplementationKind.MOLLIKEY, local)
        val b = Bridges(listOf(phone, words), choose(SPELLING to "phone", COMPLETION to "words"))
        b.suggest(plain, "the code is 4471 and my name is Hel") {}
        assertEquals("the current word only", SuggestionRequest("Hel", null, "en", 3, setOf(SPELLING)), phone.asked.single())
        assertEquals("the current and previous word", SuggestionRequest("Hel", "is", "en", 3, setOf(COMPLETION)), words.asked.single())
        listOf("Hello, wor", "don’t").forEach { b.suggest(plain, it) {} }
        assertEquals(listOf("wor" to "Hello", "don’t" to null), words.asked.drop(1).map { it.currentWord to it.previousWord })
    }

    @Test fun aProviderCountsOnlyForWhatItWasAskedFor() {
        val pushy = Fake("pushy", ImplementationKind.PLATFORM, system, caps = setOf(SPELLING), answer = { r ->
            listOf(Suggestion.correction(r, "hell"), Suggestion.completion(r, "hello"), Suggestion.nextWord("world")) })
        var got: Proposals? = null
        Bridges(listOf(pushy), choose(SPELLING to "pushy")).suggest(plain, "hel") { got = it }
        assertEquals(listOf("hell"), got!!.items.map { it.text })
    }

    @Test fun aLateAnswerToAnOlderRequestIsDropped() {
        val slow = Fake("slow", ImplementationKind.MOLLIKEY, local, holdReplies = true)
        val b = Bridges(listOf(slow))
        val delivered = mutableListOf<List<String>>()
        b.suggest(plain, "he") { delivered += it.items.map { s -> s.text } }
        b.suggest(plain, "hel") { delivered += it.items.map { s -> s.text } }
        slow.held[0](); assertTrue("the answer for 'he' came after 'hel' was asked", delivered.isEmpty())
        slow.held[1](); assertEquals(listOf(listOf("helx")), delivered)
        b.suggest(plain, "help") { delivered += it.items.map { s -> s.text } }; b.cancel(); slow.held[2]()
        assertEquals("cancelled requests deliver nothing", 1, delivered.size)
        assertTrue("the provider was told", slow.cancels > 0)
    }

    @Test fun replacingARequestPreservesProviderHealthButChangingRouteCancelsIt() {
        val first = Fake("first", ImplementationKind.MOLLIKEY, local, holdReplies = true)
        val second = Fake("second", ImplementationKind.MOLLIKEY, local, holdReplies = true)
        val b = Bridges(listOf(first, second), choose(COMPLETION to "first"))
        b.suggest(plain, "he") {}; b.suggest(plain, "hel") {}
        assertEquals("the provider owns replacement and stall health", 0, first.cancels)
        b.settings = choose(COMPLETION to "second"); b.suggest(plain, "hel") {}
        assertEquals("a route no longer in use is withdrawn", 1, first.cancels)
        b.cancel(); assertEquals(1, second.cancels)
    }

    @Test fun answersAreCleaned() {
        val messy = Fake("messy", ImplementationKind.MOLLIKEY, local, answer = { r ->
            listOf("hel", "", "help", "help", "hello", "helium", "helm").map { Suggestion.completion(r, it) } +
                Suggestion("for another word", Suggestion.Kind.COMPLETION, Suggestion.Edit.ReplaceWord("xyz", "abc"))
        })
        var got = emptyList<Suggestion>()
        Bridges(listOf(messy)).suggest(plain, "hel") { got = it.items }
        assertEquals(listOf("help", "hello", "helium"), got.map { it.text })
    }

    // Accepting: the proposal carries its edit; the strip only shows it.

    private fun proposalsFor(b: Bridges, text: String): Proposals { var p: Proposals? = null; b.suggest(plain, text) { p = it }; return p!! }

    @Test fun eachKindOfProposalChangesTheTextTheWayItSays() {
        val spelling = Fake("spell", ImplementationKind.MOLLIKEY, local, caps = setOf(SPELLING, COMPLETION, NEXT_WORD), answer = { r ->
            when (r.currentWord) {
                "teh" -> listOf(Suggestion.correction(r, "the"))
                "hel" -> listOf(Suggestion.completion(r, "hello"))
                "" -> listOf(Suggestion.nextWord("world"))
                else -> emptyList()
            }
        })
        val b = Bridges(listOf(spelling), choose(SPELLING to "spell", COMPLETION to "spell", NEXT_WORD to "spell"))
        for ((before, after) in listOf("I saw teh" to "I saw the ", "say hel" to "say hello ", "hello " to "hello world ")) {
            val f = Field(before)
            assertTrue(before, b.accept(f, proposalsFor(b, f.text), 0))
            assertEquals(after, f.text)
        }
    }

    @Test fun aProposalIsRefusedOnceItNoLongerFits() {
        val b = Bridges(listOf(Fake("p", ImplementationKind.MOLLIKEY, local)))
        // Made in field A, accepted after switching to field B, which ends with the same word: refused, B untouched.
        val a = Field("in field A hel"); val fromA = proposalsFor(b, a.text)
        b.fieldChanged()
        val bField = Field("in field B hel")
        assertFalse(b.accept(bField, fromA, 0)); assertEquals("in field B hel", bField.text)
        // A late answer from field A, after the switch, is never delivered.
        val slow = Fake("slow", ImplementationKind.MOLLIKEY, local, holdReplies = true)
        val b2 = Bridges(listOf(slow)); var late: Proposals? = null
        b2.suggest(plain, "hel") { late = it }; b2.fieldChanged(); slow.held.single()()
        assertNull(late)
        // The word changed since: refused.
        val f = Field("say hel"); val p = proposalsFor(b, f.text); f.text = "say help"
        assertFalse(b.accept(f, p, 0)); assertEquals("say help", f.text)
        // A selection: refused. An index that isn't there: refused.
        val g = Field("say hel", selection = true); assertFalse(b.accept(g, proposalsFor(b, g.text), 0))
        val h = Field("say hel"); assertFalse(b.accept(h, proposalsFor(b, h.text), 5)); assertEquals("say hel", h.text)
    }

    @Test fun yourOwnWordsCompleteWhatIsTyped() {
        val words = WordListSuggestions(listOf("Hello there", "help me please", "hello", "  ", "Thank you"))
        assertTrue(words.info.dataUse.staysInMolliKey)
        assertEquals(setOf(ContextNeed.CURRENT_WORD), words.info.dataUse.needs)
        val b = Bridges(listOf(words))
        val p = proposalsFor(b, "Hel")
        assertEquals(listOf("Hello", "Hello there", "Help me please"), p.items.map { it.text })
        val f = Field("Hel"); assertTrue(b.accept(f, p, 1)); assertEquals("Hello there ", f.text)
        assertEquals(Availability.NeedsSetup("Add phrases to suggest them"), WordListSuggestions(emptyList()).availability())
    }

    @Test fun aStalledProviderGetsOneFreshStartThenIsGivenUpOnUntilSomethingChanges() {
        val g = StallGuard(2000)
        assertEquals(StallGuard.Action.GO, g.beforeRequest(0)); g.sent(0)
        g.sent(1500)   // a newer request replacing the first doesn't restart the clock
        assertEquals(StallGuard.Action.GO, g.beforeRequest(1900))
        assertEquals("unanswered for over 2 s: one fresh start", StallGuard.Action.RESTART, g.beforeRequest(2100)); g.sent(2100)
        assertEquals("the fresh start stalls too: give up", StallGuard.Action.GIVE_UP, g.beforeRequest(4200))
        assertTrue(g.givenUp); assertEquals("and stay given up", StallGuard.Action.GIVE_UP, g.beforeRequest(99999))
        g.reset(); assertEquals(StallGuard.Action.GO, g.beforeRequest(100000))
        // An answer proves it alive and earns a new fresh start later; withdrawn requests owe no answer.
        g.sent(0); assertEquals(StallGuard.Action.RESTART, g.beforeRequest(2500)); g.sent(2500); g.answered()
        g.sent(3000); assertEquals(StallGuard.Action.RESTART, g.beforeRequest(5500))
        g.sent(6000); g.withdrawn(); assertEquals(StallGuard.Action.GO, g.beforeRequest(20000))
    }

    @Test fun choicesAreKeptAsOnePlainLineAndUnknownsAreDropped() {
        val s = choose(SPELLING to "android.spellchecker", COMPLETION to "mollikey.words").with(NEXT_WORD, BridgeSettings.Choice(false, null))
        assertEquals("v1;SPELLING=1,android.spellchecker;COMPLETION=1,mollikey.words;NEXT_WORD=0,", s.encode())
        assertEquals(s, BridgeSettings.decode(s.encode()))
        assertEquals(BridgeSettings(mapOf(COMPLETION to BridgeSettings.Choice(true, "x"))), BridgeSettings.decode("v1;TELEPATHY=1,y;COMPLETION=1,x;broken"))
        assertNull(BridgeSettings.decode("v9;COMPLETION=1,x")); assertNull(BridgeSettings.decode(""))
    }

    @Test fun aCompositionOwnsTheStripAndProposalsShowOtherwise() {
        val p = Proposals(field = 1, items = listOf(Suggestion.completion(SuggestionRequest("ni", null, null, 3), "nice")))
        assertEquals("composing: the input method's candidates, no proposals", listOf(AssistItem.Composition(0, "你"), AssistItem.Composition(1, "尼")),
            AssistSurface.items(composing = true, candidates = listOf("你", "尼"), proposals = p))
        assertEquals("composing without candidates yet: still no proposals", emptyList<AssistItem>(), AssistSurface.items(true, emptyList(), p))
        val shown = AssistSurface.items(composing = false, candidates = emptyList(), proposals = p)
        assertEquals(listOf("nice"), shown.map { it.text }); assertEquals(p.items[0], (shown.single() as AssistItem.Proposal).suggestion)
        assertEquals(emptyList<AssistItem>(), AssistSurface.items(false, emptyList(), null))
    }

    /**
     * Test-only components can't ship: they live only in the debug source set, which release builds don't include, and
     * nothing in the main source set names them (checked once by inspecting a release APK as well, D48).
     */
    @Test fun testOnlyComponentsLiveOnlyInTheDebugBuild() {
        val app = File("../app/src")
        val testOnly = listOf("TestSpellCheckerService", "TestHostActivity")
        val main = File(app, "main").walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }.toList()
        assertTrue(main.isNotEmpty())
        val named = main.flatMap { f -> testOnly.filter { it in f.readText() }.map { "${f.name}: $it" } }
        assertTrue("main sources name test-only components: $named", named.isEmpty())
        testOnly.forEach { c -> assertTrue("$c is defined in the debug source set", File(app, "debug/java/dev/mollikey/app/$c.kt").isFile) }
    }

    /** Keyboards never name a provider: the model, compiler, resolver and runtime don't know Bridges exist. */
    @Test fun keyboardsAndTheirRuntimeDoNotDependOnBridges() {
        val src = File("src/main/kotlin/dev/mollikey/core")
        val offenders = listOf("model", "compile", "resolve", "runtime", "semantics", "validation", "language", "edit").flatMap { pkg ->
            File(src, pkg).walkTopDown().filter { it.isFile && it.extension == "kt" && "dev.mollikey.core.bridge" in it.readText() }.map { "$pkg/${it.name}" }.toList()
        }
        assertTrue("Bridge references in keyboard semantics: $offenders", offenders.isEmpty())
    }
}
