package dev.mollikey.app

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.media.AudioManager
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.PersistableBundle
import android.os.SystemClock
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mollikey.app.data.Repository
import dev.mollikey.app.data.soundLengthMs
import dev.mollikey.app.ime.AndroidPlatform
import dev.mollikey.app.ime.RecentClips
import dev.mollikey.core.model.Asset
import dev.mollikey.core.model.AssetType
import dev.mollikey.core.resolve.FeedbackCue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class SliceB1HardeningTest {
    @get:Rule val clipboardSafety = DeviceClipboardSafety()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val repo = Repository.get(ctx)

    @Test
    fun soundLengthMsAcceptsRealWavAndRejectsVideoOrCorruptContainer() {
        val data = ByteArray(8000) { (it % 7).toByte() }
        fun le(v: Int, k: Int) = ByteArray(k) { (v shr (8 * it)).toByte() }
        val wav = "RIFF".toByteArray() + le(36 + data.size, 4) + "WAVEfmt ".toByteArray() + le(16, 4) +
            le(1, 2) + le(1, 2) + le(16000, 4) + le(32000, 4) + le(2, 2) + le(16, 2) +
            "data".toByteArray() + le(data.size, 4) + data

        val wavMs = soundLengthMs(wav)
        assertNotNull("WAV container must be accepted via MediaExtractor + MediaMetadataRetriever", wavMs)
        assertTrue("WAV duration positive: $wavMs", wavMs!! > 0L)

        assertNull("Garbage bytes must be rejected", soundLengthMs("not-audio".toByteArray()))

        // Real MP4 container with a video track (0 audio tracks): must be rejected.
        val mp4File = File(ctx.cacheDir, "slice-b1-video-only.mp4")
        try {
            val muxer = MediaMuxer(mp4File.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 16, 16).apply {
                    setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0x00, 0x0a)))
                    setByteBuffer("csd-1", java.nio.ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1, 0x68, 0xce.toByte(), 0x3c, 0x80.toByte())))
                }
                val track = muxer.addTrack(videoFormat)
                muxer.start()
                val sample = java.nio.ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1, 0x65, 0x88.toByte(), 0x84.toByte(), 0x21))
                val info = android.media.MediaCodec.BufferInfo().apply {
                    offset = 0
                    size = sample.remaining()
                    presentationTimeUs = 0L
                    flags = android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME
                }
                muxer.writeSampleData(track, sample, info)
                muxer.stop()
            } finally {
                runCatching { muxer.release() }
            }
            val videoBytes = mp4File.readBytes()
            assertNull("Video MP4 container must be rejected by MediaExtractor", soundLengthMs(videoBytes))
        } finally {
            mp4File.delete()
        }
    }

    @Test
    fun feedbackSuppressesCustomSoundAndSpeechInSensitiveFields() {
        var currentInfo: EditorInfo? = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val platform = AndroidPlatform(ctx, repo, null, { null }, { currentInfo })
        val chime = Asset("audio-chime", AssetType.AUDIO, "audio/wav", "builtin/chime.wav")
        try {
            inst.runOnMainSync {
                platform.feedback(FeedbackCue(haptic = null, sound = true, soundAssetId = chime.id, spokenText = "a", languageTag = "en"), chime)
            }
            assertNull("Sensitive field must not play custom key sound asset", TestHooks.lastFeedbackSound(platform))
            assertNull("Sensitive field must not request speech", TestHooks.lastSpeech(platform))
            assertFalse("Sensitive field must neither load SoundPool nor open OfflineSpeech", platform.holdsMedia)
        } finally {
            inst.runOnMainSync { platform.destroy() }
        }
    }

    @Test
    fun playAudioAndReleaseStayReusableUntilDestroy() {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        Assume.assumeTrue("Device not in normal audio mode", am.mode == AudioManager.MODE_NORMAL)
        val platform = AndroidPlatform(ctx, repo, null, { null }, { null })
        val chime = Asset("audio-chime", AssetType.AUDIO, "audio/wav", "builtin/chime.wav")
        try {
            var startedFirst = false
            inst.runOnMainSync { startedFirst = platform.playAudio(chime) }
            assertTrue("playAudio starts on background executor", startedFirst)

            inst.runOnMainSync { platform.release() }
            assertFalse("release() immediately clears holdsMedia", platform.holdsMedia)

            var startedAfterRelease = false
            inst.runOnMainSync { startedAfterRelease = platform.playAudio(chime) }
            assertTrue("platform remains reusable after release()", startedAfterRelease)

            inst.runOnMainSync { platform.destroy() }
            assertFalse("destroy() immediately clears holdsMedia", platform.holdsMedia)

            var startedAfterDestroy = true
            inst.runOnMainSync { startedAfterDestroy = platform.playAudio(chime) }
            assertFalse("destroy() shuts down audio executor", startedAfterDestroy)
        } finally {
            inst.runOnMainSync { platform.destroy() }
        }
    }

    @UsesDeviceClipboard
    @Test
    fun recentClipsSkipsSensitiveClipAndResetsDedupOnClearAndStop() {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clips = RecentClips(ctx)
        ActivityScenario.launch(TestHostActivity::class.java).use { scenario ->
            // Android 10+ restricts ClipboardManager.getPrimaryClip() to apps with default IME
            // status or window focus; wait for the host window to acquire focus before reading.
            val deadline = SystemClock.uptimeMillis() + 5_000
            var focused = false
            while (!focused && SystemClock.uptimeMillis() < deadline) {
                scenario.onActivity { focused = it.hasWindowFocus() }
                if (!focused) SystemClock.sleep(50)
            }
            assertTrue("TestHostActivity must acquire window focus to read clipboard", focused)
            try {
                inst.runOnMainSync {
                    val sensitive = ClipData.newPlainText("secret", "pw-secret-42").apply {
                        description.extras = PersistableBundle().apply {
                            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                    }
                    cm.setPrimaryClip(sensitive)
                }
                SystemClock.sleep(100)
                clips.capture()
                assertTrue("Sensitive clip must never be captured", clips.current().isEmpty())

                inst.runOnMainSync {
                    cm.setPrimaryClip(ClipData.newPlainText("plain", "public-clip-42"))
                }
                SystemClock.sleep(100)
                clips.capture()
                assertEquals(listOf("public-clip-42"), clips.current().map { it.text })

                clips.clear()
                assertTrue(clips.current().isEmpty())
                clips.capture()
                assertEquals("clear() allows re-capturing the current plain clip", listOf("public-clip-42"), clips.current().map { it.text })

                clips.stop()
                assertTrue(clips.current().isEmpty())
                clips.capture()
                assertEquals("stop() allows re-capturing on next session", listOf("public-clip-42"), clips.current().map { it.text })
            } finally {
                clips.stop()
            }
        }
    }
}
