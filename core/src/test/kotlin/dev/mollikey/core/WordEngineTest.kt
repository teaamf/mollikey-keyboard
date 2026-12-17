package dev.mollikey.core

import dev.mollikey.core.bridge.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** D49, D55: MolliKey's own words: completion, corrections and next words, on the phone, from lists the person controls. */
class WordEngineTest {
    @get:Rule val tmp = TemporaryFolder()

    private val english = Lexicon.parse("""
        # word<TAB>count
        the	5000
        was	900
        wait	400
        waiting	300
        want	350
        water	120
        Paris	50
        paris	2
        the wait	40
        the water	90
    """.trimIndent())

    @Test fun completesMostUsedFirstKeepingTheTypedCase() {
        assertEquals(listOf("was", "wait", "want"), english.complete("wa", 3))
        assertEquals("the typed capital stays", listOf("Was", "Wait"), english.complete("Wa", 2))
        assertEquals("a name keeps its usual spelling", listOf("Paris"), english.complete("par", 1))
    }

    @Test fun correctsTheOwnersExamplesButNotWordsStillBeingTyped() {
        assertEquals(listOf("waiting"), english.correct("waitting"))
        assertEquals(listOf("waiting"), english.correct("wiating"))
        assertTrue("still typing a known word: no correction", english.correct("wa").isEmpty())
        assertTrue("known: no correction", english.correct("wait").isEmpty())
        assertEquals("two mistakes in a longer word", listOf("waiting"), english.correct("waitign"))
    }

    @Test fun nextWordsFollowThePreviousWord() {
        assertEquals(listOf("water", "wait"), english.following("The", 3))
    }

    @Test fun theEngineAnswersEachCapabilityAndKeepsNothing() {
        val engine = WordEngine({ if (it == "en") english else null }, phrases = listOf("please help me"))
        fun ask(word: String, prev: String?, vararg caps: Capability): List<Suggestion> {
            var got: List<Suggestion> = emptyList()
            engine.suggest(SuggestionRequest(word, prev, "en", 3, caps.toSet())) { got = it }
            return got
        }
        assertEquals(Suggestion.Kind.CORRECTION, ask("waitting", null, Capability.SPELLING, Capability.COMPLETION).first().kind)
        assertTrue(ask("pl", null, Capability.COMPLETION).any { it.text == "please help me" })
        assertEquals(listOf("water", "wait"), ask("", "the", Capability.NEXT_WORD).map { it.text })
        assertTrue("another language: phrases only", ask("wa", null, Capability.COMPLETION).isNotEmpty())
        assertEquals(Disclosure.NO, engine.info.dataUse.keeps)
        assertFalse(engine.info.dataUse.leavesMolliKey)
    }

    @Test fun yourOwnWordsComeFirstAndPacksAddTheRest() {
        val store = WordStore(tmp.root)
        store.installPack("org.example.en", mapOf("en" to "the\t5000\nwas\t900\nwater\t100"))
        assertEquals(listOf("was", "water"), store.lexicon("en-GB")!!.complete("wa", 2))
        assertEquals(3, store.addMine("en", "Wanda, wattle\nwas"))
        assertEquals("nothing twice", 0, store.addMine("en", "WATTLE"))
        assertEquals("your word first, though the pack's are used more", "Wanda", store.lexicon("en")!!.complete("wa", 1).single())
        store.removeMine("en", "wanda")
        assertEquals(listOf("wattle", "was"), store.mine("en"))
        store.removePack("org.example.en")
        assertEquals(listOf("wattle", "was"), store.lexicon("en")!!.complete("wa", 3))
    }

    @Test fun learningIsKeptInMemoryUntilFlushedAndCanBeErased() {
        val store = WordStore(tmp.root)
        store.learn("fr", "bonjour", null); store.learn("fr", "tout", "bonjour"); store.learn("fr", "bonjour", null)
        assertNull("nothing written yet", store.lexicon("fr"))
        store.flush()
        assertEquals(listOf("bonjour"), store.lexicon("fr")!!.complete("bon", 3))
        assertEquals(listOf("tout"), store.lexicon("fr")!!.following("bonjour", 3))
        assertEquals("numbers are never learned (they may be codes)", Unit, store.learn("fr", "4921", null))
        store.eraseLearned()
        assertNull(store.lexicon("fr"))
    }

    @Test fun anInventedLanguageHasItsOwnWords() {
        val store = WordStore(tmp.root)
        store.addMine("x-mine", "ϣⲀ ϣⲔ")
        assertEquals(2, store.lexicon("x-mine")!!.complete("ϣ", 5).size)
        assertNull("not mixed with another private language", store.lexicon("x-other"))
    }
}
