package dev.mollikey.app.data

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.mollikey.app.ime.AndroidEditor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioIngestValidationTest {
    @Test
    fun validateAudioTracksRejectsZeroAudioAndAnyVideoTrack() {
        assertNull("0 tracks rejected", validateAudioTracks(emptyList(), 500L, 500L))
        assertNull("non-audio track rejected", validateAudioTracks(listOf("application/octet-stream"), 500L, 500L))
        assertNull("video-only container rejected", validateAudioTracks(listOf("video/avc"), 500L, 500L))
        assertNull(
            "mixed audio+video container rejected (D31 negative control)",
            validateAudioTracks(listOf("audio/mp4a-latm", "video/avc"), 500L, 500L),
        )
        assertNull(
            "uppercase video track MIME rejected",
            validateAudioTracks(listOf("AUDIO/MP4A-LATM", "VIDEO/HEVC"), 500L, 500L),
        )
    }

    @Test
    fun validateAudioTracksAcceptsAudioFormatsAndFallsBackBetweenRetrieverAndExtractor() {
        assertEquals(
            "WAV/PCM omitting MediaFormat.KEY_DURATION uses MediaMetadataRetriever duration",
            250L,
            validateAudioTracks(listOf("audio/raw"), extractorDurationMs = null, retrieverDurationMs = 250L),
        )
        assertEquals(
            "Container with MediaFormat duration works if retriever returns null",
            1200L,
            validateAudioTracks(listOf("audio/ogg"), extractorDurationMs = 1200L, retrieverDurationMs = null),
        )
        assertEquals(
            "Prefers MediaMetadataRetriever duration when both exist",
            900L,
            validateAudioTracks(listOf("audio/mpeg"), extractorDurationMs = 950L, retrieverDurationMs = 900L),
        )
        assertEquals(
            "M4A audio-only accepted",
            1500L,
            validateAudioTracks(listOf("audio/mp4a-latm"), extractorDurationMs = null, retrieverDurationMs = 1500L),
        )
        assertNull(
            "Missing duration in both extractor and retriever is refused",
            validateAudioTracks(listOf("audio/raw"), extractorDurationMs = null, retrieverDurationMs = null),
        )
    }

    @Test
    fun sensitiveInputFlagsMatchPasswordsAndNoPersonalizedLearning() {
        assertTrue(AndroidEditor.isSensitiveInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, 0))
        assertTrue(AndroidEditor.isSensitiveInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, 0))
        assertTrue(AndroidEditor.isSensitiveInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, 0))
        assertTrue(AndroidEditor.isSensitiveInput(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, 0))
        assertTrue(AndroidEditor.isSensitiveInput(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
        assertFalse(AndroidEditor.isSensitiveInput(InputType.TYPE_CLASS_TEXT, 0))
        assertFalse(AndroidEditor.isSensitiveInput(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, 0))
    }
}
