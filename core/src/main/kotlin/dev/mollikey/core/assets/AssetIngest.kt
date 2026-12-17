package dev.mollikey.core.assets

import dev.mollikey.core.model.AssetType
import java.security.MessageDigest

/**
 * User files entering MolliKey (D40). Only what the runtime can use is accepted, decided from the bytes themselves,
 * never from a file name or a declared MIME type. Limits exist because the IME is latency-sensitive: nothing large is
 * ever decoded while a key appears or sounds.
 */
object AssetIngest {
    const val MAX_IMAGE_BYTES = 2 * 1024 * 1024
    const val MAX_AUDIO_BYTES = 2 * 1024 * 1024
    const val MAX_IMAGE_SIDE = 2048
    /** A sound plays on a key press or is sent as a recording: at most a minute, as long as MolliKey records (D44). */
    const val MAX_AUDIO_MS = 60_000L
    /** Encoders pad the end: a recording stopped at exactly a minute can read a little longer. */
    private const val AUDIO_SLACK_MS = 1_000L

    /** What the content is: the asset type, MIME type and the file extension MolliKey stores it under. */
    data class Kind(val type: AssetType, val mimeType: String, val extension: String)

    sealed class Result {
        data class Accepted(val kind: Kind, val sha256: String, val size: Long, val width: Int? = null, val height: Int? = null) : Result()
        data class Refused(val reason: String) : Result()
    }

    /**
     * Sniff, then check limits. [decodes] is the platform's full decode check for images (a PNG header followed by
     * garbage must not pass); [soundLength] is the platform's reading of a sound's length in milliseconds (null when
     * it can't be read). Each is skipped when absent (pure JVM tests check headers only).
     */
    fun check(bytes: ByteArray, soundLength: ((ByteArray) -> Long?)? = null, decodes: ((Kind, ByteArray) -> Boolean)? = null): Result {
        if (bytes.isEmpty()) return Result.Refused("The file is empty")
        val kind = sniff(bytes) ?: return Result.Refused("Not a supported image (PNG, JPEG, WebP) or sound (WAV, OGG, MP3, M4A)")
        val max = if (kind.type == AssetType.AUDIO) MAX_AUDIO_BYTES else MAX_IMAGE_BYTES
        if (bytes.size > max) return Result.Refused("The file is ${bytes.size / 1024} KB; the limit is ${max / 1024} KB")
        var w: Int? = null; var h: Int? = null
        if (kind.type == AssetType.IMAGE) {
            val (iw, ih) = ImageHeader.dimensions(bytes) ?: return Result.Refused("The image is damaged (its size can't be read)")
            if (iw <= 0 || ih <= 0) return Result.Refused("The image is damaged (its size can't be read)")
            if (iw > MAX_IMAGE_SIDE || ih > MAX_IMAGE_SIDE) return Result.Refused("The image is ${iw}×${ih}; the limit is ${MAX_IMAGE_SIDE}×${MAX_IMAGE_SIDE}")
            w = iw; h = ih
        }
        if (decodes != null && !decodes(kind, bytes)) return Result.Refused("The file is damaged: it can't be decoded")
        if (kind.type == AssetType.AUDIO && soundLength != null) {
            val ms = soundLength(bytes) ?: return Result.Refused("The sound is damaged: its length can't be read")
            if (ms > MAX_AUDIO_MS + AUDIO_SLACK_MS) return Result.Refused("The sound is ${seconds(ms)} long; the limit is ${seconds(MAX_AUDIO_MS)}")
        }
        return Result.Accepted(kind, sha256(bytes), bytes.size.toLong(), w, h)
    }

    private fun seconds(ms: Long) = if (ms % 60_000 == 0L) "${ms / 60_000} minute${if (ms == 60_000L) "" else "s"}" else "${(ms + 999) / 1000} seconds"

    /** The content type from magic bytes alone. */
    fun sniff(b: ByteArray): Kind? {
        fun at(i: Int, vararg sig: Int) = b.size >= i + sig.size && sig.indices.all { (b[i + it].toInt() and 0xFF) == sig[it] }
        fun ascii(i: Int, s: String) = b.size >= i + s.length && s.indices.all { b[i + it].toInt().toChar() == s[it] }
        return when {
            at(0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> Kind(AssetType.IMAGE, "image/png", "png")
            at(0, 0xFF, 0xD8, 0xFF) -> Kind(AssetType.IMAGE, "image/jpeg", "jpg")
            ascii(0, "RIFF") && ascii(8, "WEBP") -> Kind(AssetType.IMAGE, "image/webp", "webp")
            ascii(0, "RIFF") && ascii(8, "WAVE") -> Kind(AssetType.AUDIO, "audio/wav", "wav")
            ascii(0, "OggS") -> Kind(AssetType.AUDIO, "audio/ogg", "ogg")
            ascii(0, "ID3") || (b.size > 1 && (b[0].toInt() and 0xFF) == 0xFF && (b[1].toInt() and 0xE0) == 0xE0 && (b[1].toInt() and 0x06) != 0) ->
                Kind(AssetType.AUDIO, "audio/mpeg", "mp3")
            // Only the audio-only M4A brand: "isom"/"mp42" are also video containers, which MolliKey can't play.
            ascii(4, "ftyp") && ascii(8, "M4A ") -> Kind(AssetType.AUDIO, "audio/mp4", "m4a")
            else -> null
        }
    }

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/** Image dimensions from the header, without decoding pixels. */
object ImageHeader {
    fun dimensions(b: ByteArray): Pair<Int, Int>? = try {
        fun u8(i: Int) = b[i].toInt() and 0xFF
        fun be16(i: Int) = (u8(i) shl 8) or u8(i + 1)
        fun be32(i: Int) = (be16(i) shl 16) or be16(i + 2)
        fun le16(i: Int) = u8(i) or (u8(i + 1) shl 8)
        fun le24(i: Int) = le16(i) or (u8(i + 2) shl 16)
        when (AssetIngest.sniff(b)?.mimeType) {
            "image/png" -> if (b.size >= 24 && String(b, 12, 4, Charsets.US_ASCII) == "IHDR") be32(16) to be32(20) else null
            "image/jpeg" -> {
                var i = 2; var found: Pair<Int, Int>? = null
                while (i + 9 < b.size && found == null) {
                    if (u8(i) != 0xFF) break
                    val marker = u8(i + 1); val len = be16(i + 2)
                    // SOF0..SOF15 except DHT (C4), JPG (C8) and DAC (CC) carry the frame size.
                    if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) found = be16(i + 7) to be16(i + 5)
                    else i += 2 + len
                }
                found
            }
            "image/webp" -> when (String(b, 12, 4, Charsets.US_ASCII)) {
                "VP8 " -> if (b.size >= 30) (le16(26) and 0x3FFF) to (le16(28) and 0x3FFF) else null
                "VP8L" -> if (b.size >= 25) { val bits = u8(21) or (u8(22) shl 8) or (u8(23) shl 16) or (u8(24) shl 24); ((bits and 0x3FFF) + 1) to (((bits shr 14) and 0x3FFF) + 1) } else null
                "VP8X" -> if (b.size >= 30) (le24(24) + 1) to (le24(27) + 1) else null
                else -> null
            }
            else -> null
        }
    } catch (e: IndexOutOfBoundsException) { null }
}
