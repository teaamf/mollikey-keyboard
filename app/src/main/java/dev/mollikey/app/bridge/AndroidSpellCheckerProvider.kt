package dev.mollikey.app.bridge

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import androidx.core.content.ContextCompat
import dev.mollikey.app.VariantBridge
import dev.mollikey.core.bridge.Availability
import dev.mollikey.core.bridge.Capability
import dev.mollikey.core.bridge.ContextNeed
import dev.mollikey.core.bridge.DataUse
import dev.mollikey.core.bridge.Disclosure
import dev.mollikey.core.bridge.ImplementationKind
import dev.mollikey.core.bridge.ProviderInfo
import dev.mollikey.core.bridge.StallGuard
import dev.mollikey.core.bridge.Suggestion
import dev.mollikey.core.bridge.SuggestionProvider
import dev.mollikey.core.bridge.SuggestionRequest
import java.util.Locale

/**
 * Corrections from the spell checker chosen in Android settings (D48), through the public TextServicesManager API.
 * Android only brokers the request: the text goes to that spell checker, which may be another app's (on most phones
 * Gboard's or the maker's), and what it stores or sends is up to it. So it is never on by default and never described
 * as local or offline. It receives only the router's request (the word being typed), and gives no next words.
 *
 * Availability follows the Android setting and the stall guard. A null session can mean the requested locale is
 * unsupported, so only that request gets an empty reply. The chosen service is the only one used.
 * Main thread only (the session calls back on it).
 */
class AndroidSpellCheckerProvider internal constructor(
    private val ops: Ops,
    private val clockMs: () -> Long = { SystemClock.uptimeMillis() },
) : SuggestionProvider, AutoCloseable {

    constructor(context: Context) : this(AndroidOps(context))

    internal interface SessionHandle {
        val isDisconnected: Boolean
        fun getSuggestions(word: String, cookie: Int, seq: Int, maxResults: Int)
        fun cancel()
        fun close()
    }

    internal interface Ops {
        fun hasService(): Boolean
        fun isEnabled(): Boolean
        fun hasCurrentChecker(): Boolean
        fun currentServiceId(): String?
        fun currentRecipientLabel(): String?
        fun settingsIntent(): android.content.Intent?
        fun newSession(locale: Locale?, listener: SpellCheckerSession.SpellCheckerSessionListener): SessionHandle?
    }

    private class AndroidOps(private val context: Context) : Ops {
        private val tsm = try {
            context.getSystemService(Context.TEXT_SERVICES_MANAGER_SERVICE) as? TextServicesManager
        } catch (_: Exception) {
            null
        }

        private fun current(): SpellCheckerInfo? = if (Build.VERSION.SDK_INT >= 31) {
            try {
                tsm?.currentSpellCheckerInfo
            } catch (_: Exception) {
                null
            }
        } else null

        override fun hasService(): Boolean = tsm != null

        override fun isEnabled(): Boolean {
            if (Build.VERSION.SDK_INT < 31) return true
            return try {
                tsm?.isSpellCheckerEnabled == true
            } catch (_: Exception) {
                throw UnavailableServiceException()
            }
        }

        override fun hasCurrentChecker(): Boolean {
            if (Build.VERSION.SDK_INT < 31) return true
            return try {
                tsm?.currentSpellCheckerInfo != null
            } catch (_: Exception) {
                throw UnavailableServiceException()
            }
        }

        override fun currentServiceId(): String? = try {
            current()?.id
        } catch (_: Exception) {
            null
        }

        override fun currentRecipientLabel(): String? = try {
            current()?.loadLabel(context.packageManager)?.toString()?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }

        override fun settingsIntent(): android.content.Intent? = try {
            current()?.let { i ->
                i.settingsActivity?.let {
                    android.content.Intent(android.content.Intent.ACTION_MAIN)
                        .setClassName(i.packageName, it)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        } catch (_: Exception) {
            null
        }

        override fun newSession(locale: Locale?, listener: SpellCheckerSession.SpellCheckerSessionListener): SessionHandle? {
            val t = tsm ?: return null
            val made = try {
                if (Build.VERSION.SDK_INT >= 31) {
                    t.newSpellCheckerSession(
                        SpellCheckerSession.SpellCheckerSessionParams.Builder()
                            .setLocale(locale)
                            .setShouldReferToSpellCheckerLanguageSettings(locale == null)
                            .setSupportedAttributes(SUPPORTED)
                            .build(),
                        ContextCompat.getMainExecutor(context),
                        listener,
                    )
                } else {
                    @Suppress("DEPRECATION")
                    t.newSpellCheckerSession(null, locale, listener, locale == null)
                }
            } catch (_: Exception) {
                null
            } ?: return null

            return object : SessionHandle {
                override val isDisconnected: Boolean
                    get() = try {
                        made.isSessionDisconnected
                    } catch (_: Exception) {
                        true
                    }

                override fun getSuggestions(word: String, cookie: Int, seq: Int, maxResults: Int) {
                    @Suppress("DEPRECATION")
                    made.getSuggestions(TextInfo(word, cookie, seq), maxResults)
                }

                override fun cancel() {
                    try {
                        made.cancel()
                    } catch (_: Exception) {
                    }
                }

                override fun close() {
                    try {
                        made.close()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private class UnavailableServiceException : Exception()

    private var session: SessionHandle? = null
    private var sessionLocale: Locale? = null
    private var sessionService: String? = null
    private var seq = 0
    private var pending: Pending? = null
    private class Pending(val seq: Int, val request: SuggestionRequest, val reply: (List<Suggestion>) -> Unit)
    /** A service can die without saying so: one fresh session after a stall, then given up on until something changes. */
    private val stall = StallGuard(STALL_MS)

    override val info: ProviderInfo get() = ProviderInfo(ID, "Android spell checker", setOf(Capability.SPELLING), ImplementationKind.PLATFORM,
        DataUse(recipient(), setOf(ContextNeed.CURRENT_WORD), leavesMolliKey = true, network = Disclosure.UP_TO_PROVIDER, keeps = Disclosure.UP_TO_PROVIDER))

    private fun recipient() = try {
        ops.currentRecipientLabel()
            ?.let { "the spell checker “$it” chosen in Android settings" } ?: "the spell checker chosen in Android settings"
    } catch (_: Exception) {
        "the spell checker chosen in Android settings"
    }

    /** The selected spell checker's own settings screen, when it has one (Android 12 and later say which). */
    fun settingsIntent(): android.content.Intent? = try {
        ops.settingsIntent()
    } catch (_: Exception) {
        null
    }

    override fun availability(): Availability {
        if (!ops.hasService()) return Availability.Unavailable("This phone has no spell checking service")
        val enabled = try {
            ops.isEnabled()
        } catch (_: Exception) {
            return Availability.Unavailable("This phone's spell checking service is unavailable")
        }
        if (!enabled) return Availability.NeedsSetup("Turn on the spell checker in Android settings")
        val hasChecker = try {
            ops.hasCurrentChecker()
        } catch (_: Exception) {
            return Availability.Unavailable("This phone's spell checking service is unavailable")
        }
        if (!hasChecker) return Availability.NeedsSetup("Choose a spell checker in Android settings")
        return if (stall.givenUp) {
            Availability.Unavailable("The spell checker stopped answering. It is tried again when the keyboard next opens.")
        } else {
            Availability.Available
        }
    }

    override fun suggest(request: SuggestionRequest, reply: (List<Suggestion>) -> Unit) {
        // A spell checker checks the word being typed; it has nothing to say before one is started.
        if (request.currentWord.isEmpty()) return reply(emptyList())
        // A request left unanswered for long means the service went away without saying so (D48).
        when (stall.beforeRequest(clockMs())) {
            StallGuard.Action.GO -> {}
            StallGuard.Action.RESTART -> closeSession()
            StallGuard.Action.GIVE_UP -> { closeSession(); return reply(emptyList()) }
        }
        val s = sessionFor(request.languageTag?.let(Locale::forLanguageTag)) ?: return reply(emptyList())
        if (pending != null) {
            try {
                s.cancel()
            } catch (_: Exception) {
            }
        }
        val mine = Pending(++seq, request, reply)
        pending = mine
        stall.sent(clockMs())
        // One word, so the word-level request: deprecated since API 16 in favour of sentence suggestions, still supported, and answered by services that
        // never answer the sentence-level one (Gboard's on the API 34 test emulator, D48).
        try {
            s.getSuggestions(request.currentWord, COOKIE, mine.seq, request.maxResults.coerceAtLeast(1))
        } catch (_: Exception) {
            stall.failed()
            closeSession()
            reply(emptyList())
        }
    }

    /** Whether a session with the spell-checker service is open now. */
    val isOpen: Boolean get() = session != null

    init {
        if (VariantBridge.ACTIVE) VariantBridge.attachSpellChecker(this) { stall.givenUp }
    }

    override fun cancel() {
        pending = null
        stall.withdrawn()
        try {
            session?.cancel()
        } catch (_: Exception) {
        }
    }

    /** Let go of the service (the keyboard closed). A later request opens a new session and tries a given-up service again. */
    override fun close() { stall.reset(); closeSession() }

    private fun closeSession() {
        pending = null
        try {
            session?.close()
        } catch (_: Exception) {
        }
        session = null
        sessionService = null
    }

    private fun sessionFor(locale: Locale?): SessionHandle? {
        val service = try {
            ops.currentServiceId()
        } catch (_: Exception) {
            null
        }
        session?.let { s ->
            val disconnected = try {
                s.isDisconnected
            } catch (_: Exception) {
                true
            }
            if (locale != sessionLocale || service != sessionService || disconnected) {
                if (locale != sessionLocale || service != sessionService) stall.reset()   // something changed: worth trying again
                closeSession()
            }
        }
        session?.let { return it }
        val made = try {
            ops.newSession(locale, listener)
        } catch (e: Exception) {
            if (e.isDeadServiceFailure()) stall.failed()
            null
        }
        session = made; sessionLocale = locale; sessionService = service
        return made
    }

    internal fun handleSuggestions(cookie: Int, sequence: Int, attrs: Int, suggestions: List<String>) {
        val p = pending ?: return
        if (cookie != COOKIE || sequence != p.seq) return   // an answer to an earlier request
        stall.answered()
        pending = null
        // The service's own verdict decides: only a likely typo gets corrections, and never when the service asks for no
        // suggestion list (RESULT_ATTR_DONT_SHOW_UI_FOR_SUGGESTIONS).
        if (attrs and SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY != 0 || attrs and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO == 0 ||
            attrs and DONT_SHOW_UI != 0) return p.reply(emptyList())
        p.reply(suggestions.map { Suggestion.correction(p.request, it) })
    }

    private fun answer(info: SuggestionsInfo) {
        try {
            val count = info.suggestionsCount.coerceAtLeast(0)
            val words = (0 until count).mapNotNull { info.getSuggestionAt(it) }
            handleSuggestions(info.cookie, info.sequence, info.suggestionsAttributes, words)
        } catch (_: Exception) {
        }
    }

    private val listener = object : SpellCheckerSession.SpellCheckerSessionListener {
        override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) {
            results?.forEach { s ->
                try {
                    answer(s)
                } catch (_: Exception) {
                }
            }
        }
        override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) {
            results?.forEach { s ->
                try {
                    for (i in 0 until s.suggestionsCount) s.getSuggestionsInfoAt(i)?.let(::answer)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun Throwable.isDeadServiceFailure(): Boolean {
        var cur: Throwable? = this
        var steps = 0
        while (cur != null && steps < 16) {
            if (cur is android.os.DeadObjectException || cur is android.os.RemoteException) return true
            val next = cur.cause
            if (next === cur) break
            cur = next
            steps++
        }
        return false
    }

    companion object {
        const val ID = "android.spellchecker"
        internal const val COOKIE = 0x4d4b   // "MK"
        private const val STALL_MS = 2_000L
        /** API 31; a constant, so it is compiled in, and a service on older Android never sets it. */
        @android.annotation.SuppressLint("InlinedApi")
        private const val DONT_SHOW_UI = SuggestionsInfo.RESULT_ATTR_DONT_SHOW_UI_FOR_SUGGESTIONS
        private const val SUPPORTED = SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY or SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO or
            SuggestionsInfo.RESULT_ATTR_HAS_RECOMMENDED_SUGGESTIONS or DONT_SHOW_UI
    }
}
