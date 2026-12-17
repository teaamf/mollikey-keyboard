package dev.mollikey.app.bridge

import android.content.Context
import android.database.ContentObserver
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.UserDictionary.Words
import dev.mollikey.app.VariantBridge
import dev.mollikey.core.bridge.*
import dev.mollikey.core.runtime.Lifetime
import java.util.concurrent.atomic.AtomicLong

/** Queries vocabulary only, never sends the typed word to Android's provider. No write or disk cache. */
class AndroidPersonalWords(context: Context, private val wordsUri: android.net.Uri = Words.CONTENT_URI) : SuggestionProvider, AutoCloseable {
    private val app = context.applicationContext
    private val resolver = context.applicationContext.contentResolver
    override val info = ProviderInfo(ID, "Android personal words: local matching", setOf(Capability.SPELLING, Capability.COMPLETION),
        ImplementationKind.PLATFORM, DataUse("MolliKey on this phone", setOf(ContextNeed.CURRENT_WORD), false, Disclosure.NO, Disclosure.NO), requiresChoice = true)
    @Volatile var status = "Not read yet. Choose it for spelling or completion to use it."; private set
    private val revision = AtomicLong()
    private data class Snapshot(val language: String?, val revision: Long, val loaded: Long, val lexicon: Lexicon)
    @Volatile private var snapshot: Snapshot? = null
    @Volatile private var signal: CancellationSignal? = null
    private var lifetime: Lifetime? = null
    init {
        if (VariantBridge.ACTIVE) VariantBridge.attachPersonalWords(this) { synchronized(this) { lifetime?.isOpen == true } }
    }
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            revision.incrementAndGet(); snapshot = null; status = "Personal words changed; refreshed when used."
        }
    }
    // Access permission is evaluated by the provider on each fresh query; an unavailable result can recover.
    override fun availability(): Availability = Availability.Available
    override fun suggest(request: SuggestionRequest, reply: (List<Suggestion>) -> Unit) {
        val lexicon = load(request.languageTag)
        WordEngine({ lexicon }).suggest(request, reply)
    }
    private fun load(language: String?, retries: Int = 1): Lexicon? {
        if (wordsUri == Words.CONTENT_URI && runCatching {
                app.getSystemService(android.view.inputmethod.InputMethodManager::class.java).enabledInputMethodList.none { it.packageName == app.packageName }
            }.getOrDefault(true)) {
            close(); status = "Enable MolliKey in Android's keyboard settings to read personal words."; return null
        }
        val version = revision.get()
        snapshot?.takeIf { it.language == language && it.revision == version && SystemClock.elapsedRealtime() - it.loaded < 30_000 }?.let { return it.lexicon }
        status = "Loading personal words"
        val cancellation = CancellationSignal().also { signal = it }
        return try {
            synchronized(this) {
                if (cancellation.isCanceled) return null
                if (lifetime?.isOpen != true) {
                    val fresh = Lifetime()
                    resolver.registerContentObserver(wordsUri, true, observer)
                    fresh.onClose("personal words observer") {
                        runCatching { resolver.unregisterContentObserver(observer) }
                    }
                    lifetime = fresh
                }
            }
            val tags = PersonalWords.queryLocales(language)
            val selection = if (tags.isEmpty()) "${Words.LOCALE} IS NULL" else "${Words.LOCALE} IS NULL OR ${Words.LOCALE} IN (${tags.joinToString { "?" }})"
            val rows = ArrayList<PersonalWords.Row>()
            val cursor = resolver.query(wordsUri, arrayOf(Words.WORD, Words.FREQUENCY, Words.LOCALE), selection,
                tags.toTypedArray(), null, cancellation) ?: run { status = "Personal dictionary unavailable on this phone."; return null }
            cursor.use { c ->
                while (rows.size < PersonalWords.MAX_ROWS && c.moveToNext())
                    if (!c.isNull(0)) rows += PersonalWords.Row(c.getString(0), if (c.isNull(1)) 1 else c.getInt(1), if (c.isNull(2)) null else c.getString(2))
            }
            val lex = PersonalWords.lexicon(rows.asSequence(), language)
            if (cancellation.isCanceled) return null
            if (version != revision.get()) {
                if (retries > 0) return load(language, retries - 1)
                status = "Personal words changed while loading. Try again."
                return null
            }
            snapshot = Snapshot(language, version, SystemClock.elapsedRealtime(), lex)
            status = if (lex.size == 0) "No personal words for this language." else "Personal words loaded in memory; local matching only."
            lex
        } catch (_: SecurityException) { snapshot = null; status = "Android did not allow access. Enable MolliKey in Android's keyboard settings."; null
        } catch (_: Exception) { snapshot = null; status = "Personal dictionary unavailable. Try again after checking Android settings."; null
        } finally { if (signal === cancellation) signal = null }
    }
    override fun cancel() { signal?.cancel() }
    /** Hiding clears shared vocabulary too; a subsequent visible request can open a fresh observer. */
    override fun close() {
        revision.incrementAndGet(); signal?.cancel(); snapshot = null
        synchronized(this) {
            lifetime?.close()
            lifetime = null
        }
    }
    companion object { const val ID = "android.personal.words" }
}
