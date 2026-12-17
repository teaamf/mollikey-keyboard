package dev.mollikey.app.data

import android.content.Context
import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import dev.mollikey.app.MolliKeyApplication
import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.assets.DirectoryAssetStore
import dev.mollikey.core.model.AssetType
import dev.mollikey.core.config.ConfigurationService
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.model.Asset
import dev.mollikey.core.templates.Templates
import java.io.File
import kotlinx.coroutines.launch
import java.io.InputStream

/**
 * App-side data access. Configuration is reached only through [config] (the configuration service); this class
 * adds what is Android-specific: asset files, decoded bitmaps and the runtime keyboard choice.
 * The keyboard choice is a runtime preference, not configuration (RUN-001).
 */
class Repository internal constructor(private val context: Application) {
    private val root by lazy { File(context.filesDir, "mollikey") }
    private val assetDir by lazy { File(root, "assets").apply { mkdirs() } }
    private val prefs by lazy { context.getSharedPreferences("runtime", Context.MODE_PRIVATE) }
    private val bitmaps = LruCache<String, Bitmap>(64)
    private val warmedUp = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Word lists and immutable pack dictionaries, staged by the configuration service before a draft write. */
    val words: dev.mollikey.core.bridge.WordStore by lazy { dev.mollikey.core.bridge.WordStore(File(root, "words")) }
    private val packDataLock = Any()
    private val pinyinPublication = dev.mollikey.core.assets.LatestPublication<dev.mollikey.core.language.PinyinLexicon> {
        dev.mollikey.core.language.PinyinLexicon.installed = it
    }
    var dictionaryProblem by mutableStateOf<String?>(null); private set

    /**
     * The only way in or out of configuration for the IME and the authoring UI. User files live in [assetDir]
     * (MolliKey-owned copies, D40); images are fully decoded once at ingestion, at a reduced size, so a damaged body
     * behind a valid header is refused before it can reach a key.
     */
    val config: ConfigurationService by lazy {
        LocalConfigurationService(GenerationStore(root), DirectoryAssetStore(assetDir), decodes = { kind, bytes ->
            if (kind.type != AssetType.IMAGE) true
            else BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 4 })?.also { it.recycle() } != null
        }, soundLength = ::soundLengthMs, packPayloadStore = words) { Templates.workspace() }.also { c ->
            // A new generation may point an asset id at different content.
            c.observeActive { bitmaps.evictAll() }
            c.observeDraft { reloadPinyin() }
            c.observeActive { reloadPinyin() }
        }
    }

    /**
     * Work that must finish even when the screen that started it closes: putting saved changes on the keyboard (D46).
     * Lives as long as the process; each job is short.
     */
    val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    internal val editorDrafts = EditorDrafts(config, background)

    private var selectedKeyboardTick by mutableIntStateOf(0)

    var selectedKeyboardId: String?
        get() {
            selectedKeyboardTick
            return prefs.getString("keyboard", null)
        }
        set(v) {
            prefs.edit { putString("keyboard", v) }
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                selectedKeyboardTick++
            } else {
                android.os.Handler(android.os.Looper.getMainLooper()).post { selectedKeyboardTick++ }
            }
        }

    /**
     * The person's provider choices on this phone (D48); null means the defaults. Device state: kept here, never in
     * keyboards or their exports. Read by the keyboard at every request, so a change applies at once.
     */
    /**
     * Whether the bar shows what was recently copied (D50). On unless turned off; the copies themselves are never
     * stored (RecentClips keeps them in memory only).
     */
    var clipboardChips: Boolean
        get() = prefs.getBoolean("clipboardChips", true)
        set(v) { prefs.edit { putBoolean("clipboardChips", v) } }

    var bridgeSettings: dev.mollikey.core.bridge.BridgeSettings?
        get() = prefs.getString("bridges", null)?.let(dev.mollikey.core.bridge.BridgeSettings::decode)?.let(::withWordEngine)
        set(v) { prefs.edit { putString("bridges", v?.encode()) } }

    /**
     * Once (D49): spelling and next words, which nothing inside MolliKey offered before its word engine, use it from
     * now on unless another provider was chosen for them. A choice made afterwards is the person's and stays.
     */
    private fun withWordEngine(s: dev.mollikey.core.bridge.BridgeSettings): dev.mollikey.core.bridge.BridgeSettings {
        if (prefs.getBoolean("bridgesWordEngine", false)) return s
        var out = s
        for (c in listOf(dev.mollikey.core.bridge.Capability.SPELLING, dev.mollikey.core.bridge.Capability.NEXT_WORD))
            if (s.choices[c]?.providerId == null) out = out.with(c, dev.mollikey.core.bridge.BridgeSettings.Choice(true, dev.mollikey.core.bridge.WordEngine.ID))
        prefs.edit { putBoolean("bridgesWordEngine", true); putString("bridges", out.encode()) }
        return out
    }

    /**
     * D60: packs' Pinyin dictionaries, read in the background (a full one takes a moment) and handed to the keyboard,
     * which uses the seed until then. Again whenever packs come or go.
     */
    fun reloadPinyin() {
        val ticket = pinyinPublication.request()
        background.launch {
            synchronized(packDataLock) {
                if (!pinyinPublication.isCurrent(ticket)) return@synchronized
                try {
                    words.synchronizePacks(config.dictionaryPacks(), config.retainedPackPayloads())
                    val lexicon = words.pinyinLexicon()
                    if (pinyinPublication.publishIfCurrent(ticket, lexicon)) dictionaryProblem = null
                } catch (_: java.io.IOException) {
                    if (pinyinPublication.isCurrent(ticket)) dictionaryProblem = "Could not read the saved dictionaries."
                }
            }
        }
    }

    /** Warm disk paths, preferences, configuration service, and pack Pinyin lexicons off the main thread. */
    fun warmUp() {
        assetDir
        prefs
        config
        if (warmedUp.compareAndSet(false, true)) reloadPinyin()
    }

    /**
     * D49: learn the words typed, to suggest them (counts and word pairs, on this phone only). Off unless turned on;
     * never in password or private fields; erasable.
     */
    var learnWords: Boolean
        get() = prefs.getBoolean("learnWords", false)
        set(v) { prefs.edit { putBoolean("learnWords", v) } }

    /**
     * D55: install a pack file: its keyboards and languages into the configuration (read-only), its word lists into
     * the word store. Draft/history notifications select the matching immutable payloads, including after undo.
     */
    fun installPack(bytes: ByteArray): dev.mollikey.core.config.PackResult = synchronized(packDataLock) { config.installPack(bytes) }

    fun removePack(id: String): dev.mollikey.core.config.EditResult = synchronized(packDataLock) { config.removePack(id) }


    /**
     * Opens an asset. "builtin/…" paths come from the APK; everything else from the private store.
     * Paths are resolved canonically and must stay inside their root (SEC-003).
     */
    fun openAsset(asset: Asset): InputStream? = try {
        val path = asset.path
        if (path.contains("..") || path.startsWith("/") || path.contains('\\')) null
        else if (path.startsWith("builtin/")) context.assets.open(path)
        else {
            val f = dev.mollikey.core.assets.PathContainment.requireContainedNoSymlinks(assetDir, File(assetDir, path))
            if (f.isFile) f.inputStream() else null
        }
    } catch (_: Exception) { null }

    /** Decoded once and cached by id and path: a replaced file has a new path, so it never shows a stale image. */
    fun bitmap(asset: Asset): Bitmap? {
        val key = asset.id + "|" + asset.path
        bitmaps.get(key)?.let { return it }
        val bmp = openAsset(asset)?.use { BitmapFactory.decodeStream(it) } ?: return null
        bitmaps.put(key, bmp); return bmp
    }

    /** The owned file of a user asset, for players that read files directly (no copy per use). */
    fun assetFile(asset: Asset): File? = if (!asset.isUserFile) null else try {
        dev.mollikey.core.assets.PathContainment.requireContainedNoSymlinks(assetDir, File(assetDir, asset.path))
            .takeIf { it.isFile }
    } catch (_: Exception) { null }

    companion object {
        fun get(context: Context): Repository =
            (context.applicationContext as MolliKeyApplication).repository
    }
}

/** Track-level audio container validation (pure JVM testable). */
internal fun validateAudioTracks(
    trackMimes: List<String>,
    extractorDurationMs: Long?,
    retrieverDurationMs: Long?,
): Long? {
    if (trackMimes.isEmpty()) return null
    var hasAudio = false
    for (raw in trackMimes) {
        val mime = raw.lowercase(java.util.Locale.ROOT)
        if (mime.startsWith("video/")) return null
        if (mime.startsWith("audio/")) hasAudio = true
    }
    if (!hasAudio) return null
    return retrieverDurationMs?.takeIf { it >= 0L } ?: extractorDurationMs?.takeIf { it >= 0L }
}

/** A sound's length in milliseconds, validated via MediaExtractor and read via MediaMetadataRetriever (null when unreadable or non-audio). */
internal fun soundLengthMs(bytes: ByteArray): Long? {
    fun dataSource() = object : android.media.MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position < 0 || position >= bytes.size) return -1
            if (size <= 0) return 0
            val n = minOf(size.toLong(), bytes.size.toLong() - position).toInt()
            System.arraycopy(bytes, position.toInt(), buffer, offset, n)
            return n
        }
        override fun getSize(): Long = bytes.size.toLong()
        override fun close() {}
    }
    val extractor = android.media.MediaExtractor()
    val trackMimes = mutableListOf<String>()
    var extractorDurationMs: Long? = null
    try {
        extractor.setDataSource(dataSource())
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(android.media.MediaFormat.KEY_MIME).orEmpty()
            trackMimes += mime
            if (mime.startsWith("audio/", ignoreCase = true) && format.containsKey(android.media.MediaFormat.KEY_DURATION)) {
                val us = format.getLong(android.media.MediaFormat.KEY_DURATION)
                if (us >= 0L) extractorDurationMs = maxOf(extractorDurationMs ?: 0L, us / 1000L)
            }
        }
    } catch (_: Exception) {
        return null
    } finally {
        runCatching { extractor.release() }
    }
    if (validateAudioTracks(trackMimes, extractorDurationMs = 0L, retrieverDurationMs = 0L) == null) return null
    val r = android.media.MediaMetadataRetriever()
    val retrieverDurationMs = try {
        r.setDataSource(dataSource())
        r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
    } catch (_: RuntimeException) {
        null
    } finally {
        runCatching { r.release() }
    }
    return validateAudioTracks(trackMimes, extractorDurationMs, retrieverDurationMs)
}
