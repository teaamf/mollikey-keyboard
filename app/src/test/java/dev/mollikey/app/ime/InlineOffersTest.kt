package dev.mollikey.app.ime

import org.junit.Assert.assertEquals
import org.junit.Test

class InlineOffersTest {
    @Test fun lateInflationCannotRestoreChipsFromTheFieldThatWasLeft() {
        var shown = emptyList<String>(); val offers = InlineOffers<String> { shown = it }
        val late = offers.begin(1)
        offers.clear() // onFinishInput, even if inflation is still in flight
        late(0, "old chip view")
        assertEquals(emptyList<String>(), shown)
    }

    @Test fun newerResponseWinsEvenWhenTheOlderOneFinishesLast() {
        var shown = emptyList<String>(); val offers = InlineOffers<String> { shown = it }
        val old = offers.begin(2); old(0, "old first")
        val newest = offers.begin(2)
        newest(1, "second"); newest(0, "first")
        old(1, "old last")
        assertEquals(listOf("first", "second"), shown)
        offers.begin(0); newest(0, "duplicate callback")
        assertEquals(emptyList<String>(), shown)
    }

    @Test fun missingViewsAndDuplicateCallbacksDoNotPublishIncompleteOrDuplicateBatches() {
        val publications = mutableListOf<List<String>>(); val offers = InlineOffers<String> { publications += it }
        val ready = offers.begin(2)
        ready(0, null); ready(0, "duplicate")
        assertEquals(listOf(emptyList<String>()), publications)
        ready(1, "available")
        assertEquals(listOf(emptyList<String>(), listOf("available")), publications)
    }
}
