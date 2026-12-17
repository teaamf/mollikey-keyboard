package dev.mollikey.core.bridge

import dev.mollikey.core.runtime.EditorPort
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/*
 * Bridges (D48): adapters between a MolliKey capability and an implementation outside MolliKey's semantic model: the
 * phone's own services, a MolliKey engine, later an installed plugin or a learned model. Keyboards, groups, placements
 * and keys never name a provider; changing provider changes nothing in a keyboard, and a keyboard is fully usable with
 * every Bridge off (typing, navigation, editing, authored input methods, states, feedback). Provider choices are device
 * state, never part of an exported keyboard.
 *
 * Every provider has the same small envelope ([ProviderInfo]); each capability has a typed contract where its meaning
 * differs ([SuggestionProvider] serves the three suggestion capabilities). There is deliberately no execute-anything
 * interface: providers propose, MolliKey validates, the person accepts, MolliKey edits.
 */

/**
 * What MolliKey asks for, in its own terms. Each capability has its own provider choice, so better spelling from one
 * provider never switches off another's completions. [proposes]: the kind of suggestion it may return.
 */
enum class Capability(val proposes: Suggestion.Kind) {
    /** Another word for a misspelt one. */
    SPELLING(Suggestion.Kind.CORRECTION),
    /** The rest of the word or phrase being typed. */
    COMPLETION(Suggestion.Kind.COMPLETION),
    /** The word after, when none is being typed. */
    NEXT_WORD(Suggestion.Kind.NEXT_WORD),
}

/**
 * Where a provider runs, as a **trust boundary**, not as a way of computing: a rule list, a dictionary or an embedded
 * model inside MolliKey are all [MOLLIKEY]. Says nothing about privacy on its own: see [DataUse].
 */
enum class ImplementationKind {
    /** Inside MolliKey's own process (which has no INTERNET permission, so it cannot reach a network). */
    MOLLIKEY,
    /** Reached through a public Android API. Android may only broker it: the code that gets the text can be another app's. */
    PLATFORM,
    /** Another installed app offering a capability to MolliKey directly. */
    INSTALLED,
}

/** An answer about a provider's behaviour that MolliKey can give for sure only for its own code. */
enum class Disclosure { NO, YES, UP_TO_PROVIDER }

/**
 * What of the text a provider is given (its context budget). The router passes exactly what the provider declares, so
 * data minimisation is enforced, not promised. Nothing else exists to ask for yet.
 */
enum class ContextNeed { CURRENT_WORD, PREVIOUS_WORD }

/**
 * What happens to what a provider is given, stated so it can be shown plainly and enforced:
 * [recipient] who actually receives it, in plain words (for a brokered service, the service, not Android);
 * [needs] what of the text it is given; [leavesMolliKey] (handed to another process);
 * [network] (may be sent off the phone); [keeps] (stored or learned from, to personalise later).
 * "Android-provided" is not "on-device", and neither is "offline".
 */
data class DataUse(val recipient: String, val needs: Set<ContextNeed>, val leavesMolliKey: Boolean, val network: Disclosure, val keeps: Disclosure) {
    /** Nothing leaves MolliKey and nothing is kept: such a provider may be on by default. */
    val staysInMolliKey get() = !leavesMolliKey && network == Disclosure.NO && keeps == Disclosure.NO
}

/** The common envelope of every provider. [id] is stable across versions and devices (settings refer to it). */
data class ProviderInfo(val id: String, val name: String, val capabilities: Set<Capability>, val kind: ImplementationKind, val dataUse: DataUse,
                        val requiresChoice: Boolean = false)

sealed class Availability {
    data object Available : Availability()
    /** Usable after the person does something ([what], in plain words), for example turning a service on. */
    data class NeedsSetup(val what: String) : Availability()
    data class Unavailable(val why: String) : Availability()
}

/** Any provider of any capability. */
interface Provider {
    val info: ProviderInfo
    /** Asked again whenever it matters (services come and go): never cached by the router. */
    fun availability(): Availability
}

/**
 * One proposal: [text] is what the strip shows, [edit] is what accepting it does to the field, so the strip never
 * decides how a kind of proposal changes text. [kind] is for presentation only (a correction may look different).
 */
data class Suggestion(val text: String, val kind: Kind, val edit: Edit) {
    enum class Kind { COMPLETION, CORRECTION, NEXT_WORD }

    sealed class Edit {
        /** Replace the word being typed, which must still be exactly [word] when accepted, with [with]. */
        data class ReplaceWord(val word: String, val with: String) : Edit()
        /** Insert [text] as the next word: accepted only while no word is being typed. */
        data class InsertWord(val text: String) : Edit()
    }

    companion object {
        /** "hel" → "hello": the rest of the word being typed. */
        fun completion(request: SuggestionRequest, word: String) = Suggestion(word, Kind.COMPLETION, Edit.ReplaceWord(request.currentWord, word))
        /** "teh" → "the": another word in place of the one being typed. */
        fun correction(request: SuggestionRequest, word: String) = Suggestion(word, Kind.CORRECTION, Edit.ReplaceWord(request.currentWord, word))
        /** "hello " → "world": the word after. */
        fun nextWord(word: String) = Suggestion(word, Kind.NEXT_WORD, Edit.InsertWord(word))
    }
}

/**
 * Only what a suggestion needs, never more: the router fills in only what the provider declared ([DataUse.needs]),
 * so [previousWord] is null for a provider that didn't ask for it. [wanted]: the capabilities it is asked for.
 */
data class SuggestionRequest(val currentWord: String, val previousWord: String?, val languageTag: String?, val maxResults: Int,
                             val wanted: Set<Capability> = setOf(Capability.COMPLETION))

/** The suggestion capabilities. May answer later and on any thread; at most one reply per request. */
interface SuggestionProvider : Provider {
    fun suggest(request: SuggestionRequest, reply: (List<Suggestion>) -> Unit)
    /** No answer is wanted any more (the field changed, the keyboard closed): free what a request holds. */
    fun cancel() {}
}

/** The field being typed in, as far as Bridges are concerned. Password and no-learning fields are [sensitive]. */
data class FieldContext(val sensitive: Boolean, val languageTag: String?)

/** Proposals for one field at one moment: [field] fences them, so they can't be accepted in another field. */
data class Proposals(val field: Long, val items: List<Suggestion>, internal val request: Long = -1)

/**
 * The person's choices, capability by capability. Device-local: kept with the phone, not with keyboards, and never
 * exported with them (which providers exist differs from phone to phone).
 */
data class BridgeSettings(val choices: Map<Capability, Choice> = emptyMap()) {
    data class Choice(val enabled: Boolean, val providerId: String?)

    fun with(capability: Capability, choice: Choice) = copy(choices = choices + (capability to choice))

    /** One line for the phone's own preferences ("v1;COMPLETION=1,mollikey.words;SPELLING=0,"). */
    fun encode(): String = "v1" + choices.entries.sortedBy { it.key }.joinToString("") { (c, ch) -> ";${c.name}=${if (ch.enabled) 1 else 0},${ch.providerId.orEmpty()}" }

    companion object {
        /** The stored choices, or null if unreadable. A capability or provider this version doesn't know is dropped, never guessed. */
        fun decode(text: String): BridgeSettings? {
            val parts = text.split(';')
            if (parts.firstOrNull() != "v1") return null
            return BridgeSettings(parts.drop(1).mapNotNull { e ->
                val (name, rest) = e.split('=', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
                val c = Capability.entries.firstOrNull { it.name == name } ?: return@mapNotNull null
                val (on, id) = rest.split(',', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
                c to Choice(on == "1", id.ifEmpty { null })
            }.toMap())
        }

        /**
         * The starting choices: a capability is on only where a provider that keeps everything inside MolliKey offers
         * it. Anything that hands typed text to another process or may use a network waits for the person to choose it.
         */
        fun defaults(providers: List<Provider>): BridgeSettings = BridgeSettings(Capability.entries.associateWith { c ->
            providers.firstOrNull { c in it.info.capabilities && it.info.dataUse.staysInMolliKey && !it.info.requiresChoice }
                ?.let { Choice(enabled = true, providerId = it.info.id) } ?: Choice(enabled = false, providerId = null)
        })
    }
}

/** Why a capability is or isn't in use right now: what the settings screen and the strip say. */
sealed class Route {
    data class Use(val provider: Provider) : Route()
    data class Off(val why: Why, val detail: String? = null) : Route()
    enum class Why { SENSITIVE_FIELD, TURNED_OFF, NO_PROVIDER_CHOSEN, PROVIDER_MISSING, NEEDS_SETUP, UNAVAILABLE, WRONG_CAPABILITY, NOT_NOW }
}

/**
 * Chooses the provider for each capability and enforces the rules no setting can weaken:
 * - in a sensitive field no provider is used at all, local ones included;
 * - only the provider the person chose for a capability is used: if it is missing or unavailable that capability is
 *   off, never quietly handed to another provider (several capabilities' providers answering together is the person's
 *   choice, not a fallback);
 * - a provider gets only the request the router builds, holding only the context the provider declared;
 * - a provider's answer counts only for the capabilities it was asked for (a spell checker can't add next words);
 * - a late answer to an older request is dropped, and proposals made for one field can't be accepted in another or
 *   after the word they were made for has changed ([accept]).
 * Not thread-safe except for providers' replies, which may come from any thread.
 */
class Bridges(providers: List<Provider>, @Volatile var settings: BridgeSettings = BridgeSettings.defaults(providers)) {
    private val byId = providers.associateBy { it.info.id }
    val providers: List<Provider> = providers.toList()
    private val generation = AtomicLong(0)
    private val field = AtomicLong(0)
    @Volatile private var asked: List<SuggestionProvider> = emptyList()

    /** Recheck after the host's thread/queue hop. Acceptance deliberately keeps D48's field-and-word rule. */
    fun isCurrent(proposals: Proposals): Boolean = proposals.field == field.get() && proposals.request == generation.get()

    fun route(capability: Capability, field: FieldContext): Route {
        if (field.sensitive) return Route.Off(Route.Why.SENSITIVE_FIELD)
        val choice = settings.choices[capability] ?: return Route.Off(Route.Why.TURNED_OFF)
        if (!choice.enabled) return Route.Off(Route.Why.TURNED_OFF)
        val id = choice.providerId ?: return Route.Off(Route.Why.NO_PROVIDER_CHOSEN)
        val p = byId[id] ?: return Route.Off(Route.Why.PROVIDER_MISSING, id)
        if (capability !in p.info.capabilities || p !is SuggestionProvider) return Route.Off(Route.Why.WRONG_CAPABILITY, id)
        return when (val a = p.availability()) {
            Availability.Available -> Route.Use(p)
            is Availability.NeedsSetup -> Route.Off(Route.Why.NEEDS_SETUP, a.what)
            is Availability.Unavailable -> Route.Off(Route.Why.UNAVAILABLE, a.why)
        }
    }

    /**
     * Ask each chosen provider for proposals for the text before the cursor ([textBefore]). Each provider is asked once,
     * for the capabilities it was chosen for, with only the context it declared. [deliver] gets the combined proposals
     * of the latest request each time a provider answers (corrections, then completions, then next words; no blanks,
     * no repeats, nothing that changes nothing, at most [max]). Returns the route of every capability.
     */
    fun suggest(field: FieldContext, textBefore: String, max: Int = 3, deliver: (Proposals) -> Unit): Map<Capability, Route> {
        val mine = generation.incrementAndGet()
        val fieldNow = this.field.get()
        val words = requestFor(textBefore, field.languageTag, max)
        val routes = Capability.entries.associateWith { c ->
            val typing = words.currentWord.isNotEmpty()
            if (typing == (c == Capability.NEXT_WORD)) Route.Off(Route.Why.NOT_NOW) else route(c, field)
        }
        val byProvider = routes.entries.mapNotNull { (c, r) -> ((r as? Route.Use)?.provider as? SuggestionProvider)?.let { it to c } }
            .groupBy({ it.first }, { it.second })
        val next = byProvider.keys.toList()
        asked.filter { it !in next }.forEach { it.cancel() }
        asked = next
        val answers = ConcurrentHashMap<Capability, List<Suggestion>>()
        for ((p, caps) in byProvider) {
            val needs = p.info.dataUse.needs
            val request = SuggestionRequest(if (ContextNeed.CURRENT_WORD in needs) words.currentWord else "",
                if (ContextNeed.PREVIOUS_WORD in needs) words.previousWord else null, words.languageTag, max, caps.toSet())
            p.suggest(request) { list ->
                if (generation.get() != mine || this.field.get() != fieldNow) return@suggest
                for (c in caps) answers[c] = list.filter { it.kind == c.proposes && fits(it, words) }
                deliver(Proposals(fieldNow, Capability.entries.flatMap { answers[it].orEmpty() }.distinctBy { it.text }.take(max), mine))
            }
        }
        return routes
    }

    private fun fits(s: Suggestion, words: SuggestionRequest) = s.text.isNotBlank() && when (val e = s.edit) {
        is Suggestion.Edit.ReplaceWord -> e.word == words.currentWord && e.with.isNotBlank() && e.with != e.word
        is Suggestion.Edit.InsertWord -> words.currentWord.isEmpty() && e.text.isNotBlank()
    }

    /** Forget any request still in flight. */
    fun cancel() { generation.incrementAndGet(); asked.forEach { it.cancel() } }

    /** Another field (or the same one started again): earlier proposals and requests no longer apply. */
    fun fieldChanged() { field.incrementAndGet(); cancel() }

    /**
     * Accept proposal [index] of [proposals] into [editor]: the edit the proposal carries, then a space. Refused (false,
     * the field untouched) when the proposals were made for another field, there is a selection, or the text no longer
     * matches what the proposal was made for. The only place proposals change text.
     */
    fun accept(editor: EditorPort, proposals: Proposals, index: Int): Boolean {
        if (proposals.field != field.get() || editor.hasSelection()) return false
        val s = proposals.items.getOrNull(index) ?: return false
        val current = requestFor(editor.textBeforeCursor(64), null, 1).currentWord
        val (remove, insert) = when (val e = s.edit) {
            is Suggestion.Edit.ReplaceWord -> if (current == e.word) e.word.length to e.with else return false
            is Suggestion.Edit.InsertWord -> if (current.isEmpty()) 0 to e.text else return false
        }
        editor.beginBatch()
        try {
            editor.finishComposingText()
            if (remove > 0) editor.deleteBefore(remove)
            editor.commitText("$insert ")
        } finally { editor.endBatch() }
        cancel()
        return true
    }

    companion object {
        private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '\'' || c == '’' || c == '-'

        /** The current word (letters, digits, apostrophes and hyphens before the cursor) and the word before it. */
        fun requestFor(textBefore: String, languageTag: String?, max: Int): SuggestionRequest {
            val current = textBefore.takeLastWhile(::isWordChar)
            val rest = textBefore.dropLast(current.length).trimEnd { !isWordChar(it) }
            val previous = rest.takeLastWhile(::isWordChar).ifEmpty { null }
            return SuggestionRequest(current, previous, languageTag, max, Capability.entries.toSet())
        }
    }
}

/**
 * For a provider that may stop answering without saying so (a killed service, D48): a request left unanswered for
 * longer than [stallMs] earns one fresh start; if the fresh start stalls too, the provider is given up on until
 * something changes ([reset]: the keyboard reopened, another service or language). Typing never waits for any of it.
 */
class StallGuard(private val stallMs: Long) {
    enum class Action { GO, RESTART, GIVE_UP }
    private var unansweredSince: Long? = null
    private var restarted = false
    var givenUp = false; private set

    /** Before sending a request at [now]: go ahead, start a new session first, or don't (given up). */
    fun beforeRequest(now: Long): Action {
        if (givenUp) return Action.GIVE_UP
        val since = unansweredSince ?: return Action.GO
        if (now - since <= stallMs) return Action.GO
        unansweredSince = null
        return if (restarted) { givenUp = true; Action.GIVE_UP } else { restarted = true; Action.RESTART }
    }
    /** Immediate binder or session failure: one fresh start, or give up immediately if already restarted. */
    fun failed(): Action {
        unansweredSince = null
        if (givenUp) return Action.GIVE_UP
        return if (restarted) {
            givenUp = true
            Action.GIVE_UP
        } else {
            restarted = true
            Action.RESTART
        }
    }
    /** Give up immediately without another retry until [reset]. */
    fun giveUp() {
        unansweredSince = null
        givenUp = true
    }
    /** A request went out: the oldest one still unanswered sets the clock (a newer one replacing it doesn't). */
    fun sent(now: Long) { if (unansweredSince == null) unansweredSince = now }
    /** Any answer at all: the provider is alive. */
    fun answered() { unansweredSince = null; restarted = false }
    /** Requests withdrawn on purpose: no answer is owed. */
    fun withdrawn() { unansweredSince = null }
    fun reset() { unansweredSince = null; restarted = false; givenUp = false }
}
