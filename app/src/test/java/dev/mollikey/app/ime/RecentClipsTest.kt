package dev.mollikey.app.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentClipsTest {
    private class FakeClipSource : RecentClips.Source {
        var meta: RecentClips.ClipMeta? = null
        var payload: RecentClips.ClipPayload? = null
        var descriptionCalls = 0
        var primaryClipCalls = 0
        var listener: (() -> Unit)? = null

        override fun description(): RecentClips.ClipMeta? {
            descriptionCalls++
            return meta
        }

        override fun primaryClipPayload(): RecentClips.ClipPayload? {
            primaryClipCalls++
            return payload
        }

        override fun addListener(onChange: () -> Unit): Any {
            listener = onChange
            return onChange
        }

        override fun removeListener(token: Any) {
            if (listener === token) listener = null
        }

        fun fireChanged() = listener?.invoke()
    }

    @Test
    fun sensitiveDescriptionSkipsPrimaryClipReadAndRecordsNothing() {
        val src = FakeClipSource().apply {
            meta = RecentClips.ClipMeta(isSensitive = true, timestamp = 100L)
            payload = RecentClips.ClipPayload(isSensitive = true, text = "hunter2")
        }
        val clips = RecentClips(src, clockMs = { 1_000L })

        clips.capture()

        assertEquals(1, src.descriptionCalls)
        assertEquals("D31: must never call primaryClip when ClipDescription is marked sensitive", 0, src.primaryClipCalls)
        assertTrue(clips.current().isEmpty())
    }

    @Test
    fun nonZeroTimestampDeduplicatesRepeatedCaptureBeforePrimaryClipRead() {
        val src = FakeClipSource().apply {
            meta = RecentClips.ClipMeta(isSensitive = false, timestamp = 500L)
            payload = RecentClips.ClipPayload(isSensitive = false, text = "hello")
        }
        val clips = RecentClips(src, clockMs = { 1_000L })

        clips.capture()
        clips.capture()

        assertEquals(2, src.descriptionCalls)
        assertEquals("D31: same non-zero timestamp must not re-read primaryClip", 1, src.primaryClipCalls)
        assertEquals(listOf("hello"), clips.current().map { it.text })
    }

    @Test
    fun zeroTimestampIsNotTreatedAsDuplicate() {
        val src = FakeClipSource().apply {
            meta = RecentClips.ClipMeta(isSensitive = false, timestamp = 0L)
            payload = RecentClips.ClipPayload(isSensitive = false, text = "first")
        }
        val clips = RecentClips(src, clockMs = { 1_000L })

        clips.capture()
        src.payload = RecentClips.ClipPayload(isSensitive = false, text = "second")
        clips.capture()

        assertEquals(2, src.primaryClipCalls)
        assertEquals(listOf("second", "first"), clips.current().map { it.text })
    }

    @Test
    fun stopAndClearResetTimestampDedup() {
        val src = FakeClipSource().apply {
            meta = RecentClips.ClipMeta(isSensitive = false, timestamp = 777L)
            payload = RecentClips.ClipPayload(isSensitive = false, text = "copied")
        }
        val clips = RecentClips(src, clockMs = { 1_000L })

        clips.capture()
        assertEquals(1, src.primaryClipCalls)
        clips.clear()
        assertTrue(clips.current().isEmpty())
        clips.capture()
        assertEquals("clear() must reset lastTimestamp", 2, src.primaryClipCalls)
        assertEquals(listOf("copied"), clips.current().map { it.text })

        clips.start { }
        assertTrue(clips.isWatching)
        clips.stop()
        assertFalse(clips.isWatching)
        assertTrue(clips.current().isEmpty())
        clips.capture()
        assertEquals("stop() must reset lastTimestamp", 3, src.primaryClipCalls)
        assertEquals(listOf("copied"), clips.current().map { it.text })
    }

    @Test
    fun listenerCallbackRespectsCanCaptureGate() {
        val src = FakeClipSource().apply {
            meta = RecentClips.ClipMeta(isSensitive = false, timestamp = 900L)
            payload = RecentClips.ClipPayload(isSensitive = false, text = "secret-context")
        }
        val clips = RecentClips(src, clockMs = { 1_000L })
        var allow = false
        var notifications = 0

        clips.start(canCapture = { allow }) { notifications++ }
        src.fireChanged()
        assertEquals("D31: gated listener must not inspect clipboard when sensitive/disabled", 0, src.descriptionCalls)
        assertEquals(0, src.primaryClipCalls)
        assertEquals(0, notifications)
        assertTrue(clips.current().isEmpty())

        allow = true
        src.fireChanged()
        assertEquals(1, src.descriptionCalls)
        assertEquals(1, src.primaryClipCalls)
        assertEquals(1, notifications)
        assertEquals(listOf("secret-context"), clips.current().map { it.text })
    }
}
