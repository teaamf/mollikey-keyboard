package dev.mollikey.app.ime

import dev.mollikey.core.runtime.OfflineVoices
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class OfflineSpeechTest {
    private class FakeEngine : OfflineSpeech.Engine {
        var choices = listOf(OfflineVoices.Voice("offline", Locale.UK, false, true))
        val spoken = mutableListOf<Pair<String, String>>()
        var closed = false
        var fail: (() -> Unit)? = null
        override fun voices() = choices
        override fun speak(text: String, voiceId: String, failed: () -> Unit): Boolean { spoken += text to voiceId; fail = failed; return true }
        override fun close() { closed = true }
    }
    private class Fixture {
        val queue = ArrayDeque<() -> Unit>()
        val engines = mutableListOf<FakeEngine>()
        val callbacks = mutableListOf<(Boolean) -> Unit>()
        val notices = mutableListOf<String>()
        val output = OfflineSpeech({ ready -> callbacks += ready; FakeEngine().also { engines += it } }, { queue += it }, notices::add, { Locale.UK })
        fun drain() { while (queue.isNotEmpty()) queue.removeFirst()() }
    }
    @Test fun startupKeepsOnlyLatestAndNeverUsesANetworkVoice() {
        val f = Fixture()
        assertTrue(f.output.speak("first fixture", "en-GB")); assertTrue(f.output.speak("latest fixture", "en-GB"))
        f.engines.single().choices = listOf(OfflineVoices.Voice("network", Locale.UK, true, true), OfflineVoices.Voice("offline", Locale.UK, false, true))
        f.callbacks.single()(true); f.drain()
        assertEquals(listOf("latest fixture" to "offline"), f.engines.single().spoken)
    }
    @Test fun hideInvalidatesAlreadyQueuedInitAndFailureCallbacksAndAllowsFreshStart() {
        val f = Fixture(); f.output.speak("old fixture", "en")
        f.callbacks[0](true); f.output.close(); f.drain()
        assertTrue(f.engines[0].closed); assertTrue(f.engines[0].spoken.isEmpty())
        f.output.speak("new fixture", "en"); f.callbacks[1](true); f.drain()
        assertEquals(1, f.engines[1].spoken.size)
        f.engines[1].fail!!(); f.output.close(); f.drain(); assertTrue(f.notices.isEmpty())
    }
    @Test fun missingEngineAndMissingOfflineVoiceReportWithoutInventingSpeechSuccess() {
        val f = Fixture(); f.output.speak("fixture", "en"); f.callbacks.single()(false); f.drain()
        assertTrue(f.notices.single().contains("no text-to-speech engine")); assertFalse(f.output.speak("fixture", "en"))
        f.output.close(); f.notices.clear(); f.output.speak("fixture", "en")
        f.engines.last().choices = listOf(OfflineVoices.Voice("download", Locale.UK, false, false))
        f.callbacks.last()(true); f.drain()
        assertTrue(f.engines.last().spoken.isEmpty()); assertTrue(f.notices.single().contains("no installed offline voice"))
    }
    @Test fun fallbackAndAsynchronousEngineFailureAreVisible() {
        val f = Fixture(); f.output.speak("fixture", "fr"); f.callbacks.single()(true); f.drain()
        assertTrue(f.notices.single().contains("phone language")); f.engines.single().fail!!(); f.drain()
        assertTrue(f.notices.last().contains("engine failed"))
    }
    @Test fun cancelPendingDropsQueuedUtteranceWithoutWedgingInFlightInitialization() {
        val f = Fixture()
        assertTrue(f.output.speak("stale first", "en"))
        f.output.cancelPending()
        f.callbacks.single()(true); f.drain()
        assertTrue("cancelled utterance must not be spoken", f.engines.single().spoken.isEmpty())
        assertTrue("cancelled utterance must not emit a notice", f.notices.isEmpty())
        assertTrue("in-flight init ready=true must remain usable", f.output.speak("fresh second", "en"))
        f.drain()
        assertEquals(listOf("fresh second" to "offline"), f.engines.single().spoken)
    }
    @Test fun cancelPendingSuppressesLateFailureNoticeFromEarlierUtterance() {
        val f = Fixture()
        assertTrue(f.output.speak("first", "en"))
        f.callbacks.single()(true); f.drain()
        f.output.cancelPending()
        f.engines.single().fail!!(); f.drain()
        assertTrue(f.notices.isEmpty())
    }
}
