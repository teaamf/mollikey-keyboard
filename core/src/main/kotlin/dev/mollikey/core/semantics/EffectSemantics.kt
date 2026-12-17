package dev.mollikey.core.semantics

import dev.mollikey.core.model.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The one authoritative description of what each Effect type means (SPEC §8, D29).
 *
 * The validator (references, checks), reachability, the runtime (availability, "current", ONE_SHOT reset, notices),
 * the renderer and accessibility (via the runtime's key status), and the editor (descriptions) all derive their
 * knowledge of an Effect from its entry here, instead of each re-learning what, say, `MoveCursor` means.
 * Execution itself stays in `KeyboardSession`, because it needs the session's private composition and editor state;
 * the entry says what an Effect means, and the session does it.
 *
 * [of] is an exhaustive `when`: a new Effect type does not compile until it has an entry.
 */
object EffectSemantics {
    @Suppress("UNCHECKED_CAST")
    fun of(e: Effect): Semantics<Effect> = when (e) {
        is Effect.CommitText -> CommitText
        is Effect.SendInputToken -> SendInputToken
        is Effect.DeleteBackward -> DeleteBackward
        is Effect.EditorAction -> EditorAction
        is Effect.SetState -> SetState
        is Effect.SetStateAndReset -> SetStateAndReset
        is Effect.ToggleState -> ToggleState
        is Effect.Navigate -> Navigate
        is Effect.NavigateHome -> NavigateHome
        is Effect.ShowPopup -> ShowPopup
        is Effect.SetInputMethod -> SetInputMethod
        is Effect.SetKeyboard -> SetKeyboard
        is Effect.DeliverAsset -> DeliverAsset
        is Effect.DeliverCommunicationPayload -> DeliverCommunicationPayload
        is Effect.SwitchInputMethod -> SwitchInputMethod
        is Effect.MoveCursor -> MoveCursor
        is Effect.ExtendSelection -> ExtendSelection
        is Effect.SelectAll -> SelectAll
        is Effect.VoiceInput -> VoiceInput
        is Effect.OpenMolliKey -> OpenMolliKey
        is Effect.ShowTools -> ShowTools
        is Effect.SelectCandidate -> SelectCandidate
        is Effect.SelectHighlightedCandidate -> SelectHighlightedCandidate
        is Effect.CandidateNext -> CandidateNext
        is Effect.CandidatePrevious -> CandidatePrevious
    } as Semantics<Effect>

    fun available(e: Effect, c: EffectContext) = of(e).available(e, c)
    /** Only CHOICE effects can be current; this is what "selected" means, whatever the theme draws. */
    fun current(e: Effect, c: EffectContext) = of(e).let { s -> s.role == EffectRole.CHOICE && s.current(e, c) }
    fun describe(e: Effect, groupName: (String) -> String = { it }) = of(e).describe(e, groupName)
    fun describe(e: Effect, groupName: (String) -> String, keyboardName: (String) -> String) =
        of(e).describe(e, groupName, keyboardName)
    fun references(e: Effect) = of(e).references(e)
    fun problems(e: Effect, ix: WorkspaceIndex) = of(e).problems(e, ix)
    fun unavailableNotice(e: Effect) = of(e).unavailableNotice(e)

    // --- Effect types for authoring --------------------------------------------------------------------------------

    /** Plain-language titles for each Effect type, by serial name. A new type without a title fails `EffectTypesTest`. */
    private val titles = mapOf(
        "CommitText" to "Type text", "SendInputToken" to "Send to the language input", "DeleteBackward" to "Delete backward",
        "EditorAction" to "Editor command", "SetState" to "Set a state", "ToggleState" to "Switch a state",
        "SetStateAndReset" to "Set a state and reset another",
        "Navigate" to "Open a group", "NavigateHome" to "Go to the first group", "ShowPopup" to "Show a pop-up group",
        "SetInputMethod" to "Switch language input", "SetKeyboard" to "Switch keyboard", "DeliverAsset" to "Play or send media", "DeliverCommunicationPayload" to "Say or type a phrase",
        "SwitchInputMethod" to "Switch keyboard app", "MoveCursor" to "Move the cursor", "ExtendSelection" to "Extend the selection",
        "SelectAll" to "Select all", "VoiceInput" to "Voice typing", "OpenMolliKey" to "Open MolliKey", "ShowTools" to "Bar tools", "SelectCandidate" to "Choose a suggestion", "SelectHighlightedCandidate" to "Choose the highlighted suggestion",
        "CandidateNext" to "Highlight the next suggestion", "CandidatePrevious" to "Highlight the previous suggestion",
    )

    /** Plain-language labels for Effect parameters, by field name. */
    private val paramLabels = mapOf(
        "text" to "Text", "token" to "Input", "action" to "Command", "stateId" to "State", "value" to "Value", "groupId" to "Group",
        "languageProfileId" to "Language", "keyboardId" to "Keyboard", "assetId" to "Media", "payloadId" to "Phrase", "direction" to "Direction",
        "index" to "Suggestion (0 is the first)", "resetStateId" to "State to reset",
    )

    /**
     * Every Effect type an author can choose, with its parameters, derived from the model itself: the serializer lists
     * the types and their fields, and each entry's [Semantics.references] says which fields name other objects. The
     * editor's forms are generated from this, so a new Effect type needs no editor code.
     */
    val types: List<EffectType> by lazy {
        val all = Effect.serializer().descriptor.getElementDescriptor(1)
        (0 until all.elementsCount).map { i ->
            val name = all.getElementName(i); val d = all.getElementDescriptor(i)
            val fields = (0 until d.elementsCount).map { d.getElementName(it) to d.getElementDescriptor(it) }.filter { it.first != "id" }
            // A sample instance tells which string fields are references, and to what.
            val sample = buildOrNull(name, fields.associate { (f, fd) -> f to placeholder(fd) })!!
            val refKinds = references(sample).associate { it.field to it.kind }
            EffectType(name, titles[name] ?: name, fields.map { (f, fd) ->
                val type = when {
                    f in refKinds -> ParamType.Ref(refKinds.getValue(f))
                    fd.kind == kotlinx.serialization.descriptors.SerialKind.ENUM -> ParamType.Choice((0 until fd.elementsCount).map(fd::getElementName))
                    fd.kind == kotlinx.serialization.descriptors.PrimitiveKind.INT -> ParamType.Number
                    else -> ParamType.Text
                }
                EffectParam(f, paramLabels[f] ?: f, type)
            })
        }.sortedBy { t -> titles.keys.indexOf(t.name).let { if (it < 0) Int.MAX_VALUE else it } }   // authoring order: typing first
    }

    internal fun hasTitle(name: String) = name in titles

    fun typeOf(e: Effect): EffectType = types.first { it.name == serialName(e) }

    /** The parameter values of [e], as the editor shows them. */
    fun values(e: Effect): Map<String, String> {
        val json = Codec.canonical.encodeToJsonElement(Effect.serializer(), e).jsonObject
        return typeOf(e).params.associate { p -> p.field to (json[p.field]?.jsonPrimitive?.content ?: "") }
    }

    /**
     * An Effect of [type] from editor values, or null while a field is unfilled or doesn't fit (an empty value, or a
     * non-number index). A single space is a value; an empty field is not. Types are checked once, by the decoder.
     */
    fun build(type: EffectType, values: Map<String, String>): Effect? = buildOrNull(type.name, type.params.associate { p ->
        p.field to JsonPrimitive(values[p.field]?.takeIf { it.isNotEmpty() } ?: return null)
    })

    private fun serialName(e: Effect) = Codec.canonical.encodeToJsonElement(Effect.serializer(), e).jsonObject["type"]!!.jsonPrimitive.content

    private fun placeholder(d: kotlinx.serialization.descriptors.SerialDescriptor): JsonPrimitive = when (d.kind) {
        kotlinx.serialization.descriptors.PrimitiveKind.INT -> JsonPrimitive(0)
        kotlinx.serialization.descriptors.SerialKind.ENUM -> JsonPrimitive(d.getElementName(0))
        else -> JsonPrimitive("x")
    }

    private fun buildOrNull(name: String, fields: Map<String, JsonPrimitive>): Effect? = try {
        Codec.canonical.decodeFromJsonElement(Effect.serializer(),
            JsonObject(mapOf("type" to JsonPrimitive(name), "id" to JsonPrimitive("")) + fields))
    } catch (e: IllegalArgumentException) { null } catch (e: kotlinx.serialization.SerializationException) { null }

    /** Up and down move by line; a single-line field has no lines (and the keys would move focus instead). */
    private fun directionAvailable(d: CursorDirection, c: EffectContext) =
        c.editorIsMultiLine || (d != CursorDirection.UP && d != CursorDirection.DOWN)

    // --- Entries ------------------------------------------------------------------------------------------------------

    private object CommitText : Semantics<Effect.CommitText>(SideEffectClass.TEXT, PrivacyClass.WRITES_TEXT, consumesOneShot = true) {
        override fun problems(e: Effect.CommitText, ix: WorkspaceIndex) = listOfNotNull(if (e.text.isEmpty()) Problem("VAL-012", "CommitText needs text") else null)
        override fun describe(e: Effect.CommitText, groupName: (String) -> String) = when {
            e.text == "\n" -> "Inserts a new line"
            e.text.isBlank() -> "Types a space"
            else -> "Types “${e.text}”"
        }
    }

    private object SendInputToken : Semantics<Effect.SendInputToken>(SideEffectClass.TEXT, PrivacyClass.WRITES_TEXT, consumesOneShot = true) {
        override fun problems(e: Effect.SendInputToken, ix: WorkspaceIndex) = listOfNotNull(if (e.token.isEmpty()) Problem("VAL-012", "SendInputToken needs a token") else null)
        override fun describe(e: Effect.SendInputToken, groupName: (String) -> String) = "Types “${e.token}” (through the language input)"
    }

    /** Starts at 32 UTF-16 units and expands only when necessary, capped at 4096; no partial deletion (SEC-007). */
    private object DeleteBackward : Semantics<Effect.DeleteBackward>(SideEffectClass.TEXT, PrivacyClass.READS_BEFORE_CURSOR) {
        override fun describe(e: Effect.DeleteBackward, groupName: (String) -> String) = "Deletes backward"
    }

    private object EditorAction : Semantics<Effect.EditorAction>(SideEffectClass.SYSTEM, PrivacyClass.WRITES_TEXT) {
        override fun describe(e: Effect.EditorAction, groupName: (String) -> String) = when (e.action) {
            EditorActionKind.ENTER -> "Enter (or the field’s action)"
            EditorActionKind.SEND -> "Send message"
            else -> e.action.name.lowercase().replaceFirstChar { it.uppercase() }
        }
    }

    private object SetState : Semantics<Effect.SetState>(SideEffectClass.STATE, PrivacyClass.NONE, EffectRole.CHOICE) {
        override fun references(e: Effect.SetState) = listOf(Reference("stateId", RefKind.STATE, e.stateId))
        override fun problems(e: Effect.SetState, ix: WorkspaceIndex) = listOfNotNull(ix.states[e.stateId]?.let { s ->
            if (e.value !in s.values) Problem("VAL-008", "'${e.value}' is not a value of state '${s.id}'") else null })
        override fun current(e: Effect.SetState, c: EffectContext) = c.stateValues[e.stateId] == e.value
        override fun describe(e: Effect.SetState, groupName: (String) -> String) = "Sets ${e.stateId} to ${e.value}"
    }

    private object SetStateAndReset : Semantics<Effect.SetStateAndReset>(SideEffectClass.STATE, PrivacyClass.NONE) {
        override fun references(e: Effect.SetStateAndReset) = listOf(
            Reference("stateId", RefKind.STATE, e.stateId), Reference("resetStateId", RefKind.STATE, e.resetStateId),
        )
        override fun problems(e: Effect.SetStateAndReset, ix: WorkspaceIndex) = listOfNotNull(
            if (e.stateId == e.resetStateId) Problem("VAL-008", "Choose a different state to reset") else null,
            ix.states[e.stateId]?.let { s ->
                if (e.value !in s.values) Problem("VAL-008", "'${e.value}' is not a value of state '${s.id}'") else null
            },
        )
        override fun available(e: Effect.SetStateAndReset, c: EffectContext) =
            e.stateId in c.stateValues && e.resetStateId in c.stateValues
        override fun describe(e: Effect.SetStateAndReset, groupName: (String) -> String) =
            "Sets ${e.stateId} to ${e.value} and resets ${e.resetStateId}"
    }

    /** Cycles values, so it never "chooses" one: shown through state variants, not as selected. */
    private object ToggleState : Semantics<Effect.ToggleState>(SideEffectClass.STATE, PrivacyClass.NONE) {
        override fun references(e: Effect.ToggleState) = listOf(Reference("stateId", RefKind.STATE, e.stateId))
        override fun describe(e: Effect.ToggleState, groupName: (String) -> String) = "Switches ${e.stateId}"
    }

    private object Navigate : Semantics<Effect.Navigate>(SideEffectClass.NAVIGATION, PrivacyClass.NONE, EffectRole.CHOICE) {
        override fun references(e: Effect.Navigate) = listOf(Reference("groupId", RefKind.GROUP, e.groupId))
        override fun available(e: Effect.Navigate, c: EffectContext) = e.groupId in c.groupIds
        override fun current(e: Effect.Navigate, c: EffectContext) = c.groupId == e.groupId
        override fun describe(e: Effect.Navigate, groupName: (String) -> String) = "Opens ${groupName(e.groupId)}"
    }

    private object NavigateHome : Semantics<Effect.NavigateHome>(SideEffectClass.NAVIGATION, PrivacyClass.NONE) {
        override fun describe(e: Effect.NavigateHome, groupName: (String) -> String) = "Returns to the keyboard’s first group"
    }

    private object ShowPopup : Semantics<Effect.ShowPopup>(SideEffectClass.NAVIGATION, PrivacyClass.NONE) {
        override fun references(e: Effect.ShowPopup) = listOf(Reference("groupId", RefKind.GROUP, e.groupId))
        override fun available(e: Effect.ShowPopup, c: EffectContext) = e.groupId in c.groupIds
        override fun describe(e: Effect.ShowPopup, groupName: (String) -> String) = "Shows ${groupName(e.groupId)} as a pop-up"
    }

    private object SetInputMethod : Semantics<Effect.SetInputMethod>(SideEffectClass.STATE, PrivacyClass.NONE, EffectRole.CHOICE) {
        override fun references(e: Effect.SetInputMethod) = listOf(Reference("languageProfileId", RefKind.LANGUAGE_PROFILE, e.languageProfileId))
        override fun available(e: Effect.SetInputMethod, c: EffectContext) = e.languageProfileId in c.languageProfileIds
        override fun current(e: Effect.SetInputMethod, c: EffectContext) = c.languageProfileId == e.languageProfileId
        override fun describe(e: Effect.SetInputMethod, groupName: (String) -> String) = "Switches language input"
    }

    private object SetKeyboard : Semantics<Effect.SetKeyboard>(SideEffectClass.NAVIGATION, PrivacyClass.NONE, EffectRole.CHOICE) {
        override fun references(e: Effect.SetKeyboard) = listOf(Reference("keyboardId", RefKind.KEYBOARD, e.keyboardId))
        override fun available(e: Effect.SetKeyboard, c: EffectContext) = e.keyboardId in c.keyboardIds
        override fun current(e: Effect.SetKeyboard, c: EffectContext) = c.keyboardId == e.keyboardId
        override fun unavailableNotice(e: Effect.SetKeyboard) = "That keyboard is not available"
        override fun describe(e: Effect.SetKeyboard, groupName: (String) -> String) = "Switches to ${e.keyboardId}"
        override fun describe(e: Effect.SetKeyboard, groupName: (String) -> String, keyboardName: (String) -> String) =
            "Switches to ${keyboardName(e.keyboardId)}"
    }

    /** Audio plays locally; images and icons need a field that accepts their MIME type (SPEC §8). */
    private object DeliverAsset : Semantics<Effect.DeliverAsset>(SideEffectClass.MEDIA, PrivacyClass.WRITES_TEXT, consumesOneShot = true) {
        override fun references(e: Effect.DeliverAsset) = listOf(Reference("assetId", RefKind.ASSET, e.assetId))
        override fun available(e: Effect.DeliverAsset, c: EffectContext) =
            c.asset(e.assetId)?.let { a -> a.type == AssetType.AUDIO || c.editorAccepts(a.mimeType) } ?: false
        override fun unavailableNotice(e: Effect.DeliverAsset) = "This app can't receive that content"
        override fun describe(e: Effect.DeliverAsset, groupName: (String) -> String) = "Plays or sends a media item"
    }

    /** May speak aloud and type (D13); speech is suppressed in sensitive fields. */
    private object DeliverCommunicationPayload : Semantics<Effect.DeliverCommunicationPayload>(SideEffectClass.MEDIA, PrivacyClass.AUDIBLE, consumesOneShot = true) {
        override fun references(e: Effect.DeliverCommunicationPayload) = listOf(Reference("payloadId", RefKind.PAYLOAD, e.payloadId))
        override fun available(e: Effect.DeliverCommunicationPayload, c: EffectContext) = e.payloadId in c.payloadIds
        override fun describe(e: Effect.DeliverCommunicationPayload, groupName: (String) -> String) = "Says or types a phrase"
    }

    private object SwitchInputMethod : Semantics<Effect.SwitchInputMethod>(SideEffectClass.SYSTEM, PrivacyClass.NONE) {
        override fun describe(e: Effect.SwitchInputMethod, groupName: (String) -> String) = "Switches to the next keyboard app"
    }

    /** The field applies its own directional semantics; the keyboard never computes offsets from text. */
    private object MoveCursor : Semantics<Effect.MoveCursor>(SideEffectClass.CURSOR, PrivacyClass.NONE) {
        override fun available(e: Effect.MoveCursor, c: EffectContext) = directionAvailable(e.direction, c)
        override fun describe(e: Effect.MoveCursor, groupName: (String) -> String) = when (e.direction) {
            CursorDirection.START -> "Moves the cursor to the start"
            CursorDirection.END -> "Moves the cursor to the end"
            else -> "Moves the cursor ${e.direction.name.lowercase()}"
        }
    }

    /** Keeps the anchor and moves the extent, with the field's own directional semantics; no text is read. */
    private object ExtendSelection : Semantics<Effect.ExtendSelection>(SideEffectClass.SELECTION, PrivacyClass.NONE) {
        override fun available(e: Effect.ExtendSelection, c: EffectContext) = directionAvailable(e.direction, c)
        override fun describe(e: Effect.ExtendSelection, groupName: (String) -> String) = when (e.direction) {
            CursorDirection.START -> "Selects to the start"
            CursorDirection.END -> "Selects to the end"
            else -> "Extends the selection ${e.direction.name.lowercase()}"
        }
    }

    private object SelectAll : Semantics<Effect.SelectAll>(SideEffectClass.SELECTION, PrivacyClass.NONE) {
        override fun describe(e: Effect.SelectAll, groupName: (String) -> String) = "Selects all text"
    }

    /** The phone's own voice keyboard listens, not MolliKey (D50); available only when the phone has one turned on. */
    private object VoiceInput : Semantics<Effect.VoiceInput>(SideEffectClass.SYSTEM, PrivacyClass.NONE) {
        override fun available(e: Effect.VoiceInput, c: EffectContext) = c.voiceInputAvailable && !c.editorIsSensitive
        override fun describe(e: Effect.VoiceInput, groupName: (String) -> String) = "Switches to the phone's voice typing"
        override fun unavailableNotice(e: Effect.VoiceInput) = "Voice typing is off in password fields, or isn't turned on on this phone (Android settings › Keyboards)."
    }

    private object ShowTools : Semantics<Effect.ShowTools>(SideEffectClass.SYSTEM, PrivacyClass.NONE) {
        override fun describe(e: Effect.ShowTools, groupName: (String) -> String) = "Shows the bar's tools, to add or remove them"
    }

    private object OpenMolliKey : Semantics<Effect.OpenMolliKey>(SideEffectClass.SYSTEM, PrivacyClass.NONE) {
        override fun describe(e: Effect.OpenMolliKey, groupName: (String) -> String) = "Opens MolliKey"
    }

    private object SelectCandidate : Semantics<Effect.SelectCandidate>(SideEffectClass.CANDIDATES, PrivacyClass.WRITES_TEXT, EffectRole.CHOICE, consumesOneShot = true) {
        override fun problems(e: Effect.SelectCandidate, ix: WorkspaceIndex) =
            listOfNotNull(if (e.index < 0) Problem("VAL-012", "SelectCandidate needs an index of 0 or more") else null)
        override fun available(e: Effect.SelectCandidate, c: EffectContext) = e.index in 0 until c.candidateCount
        override fun current(e: Effect.SelectCandidate, c: EffectContext) = e.index == c.highlightedCandidate
        override fun describe(e: Effect.SelectCandidate, groupName: (String) -> String) = "Chooses suggestion ${e.index + 1}"
    }

    private object SelectHighlightedCandidate : Semantics<Effect.SelectHighlightedCandidate>(SideEffectClass.CANDIDATES, PrivacyClass.WRITES_TEXT, consumesOneShot = true) {
        override fun available(e: Effect.SelectHighlightedCandidate, c: EffectContext) = c.candidateCount > 0
        override fun describe(e: Effect.SelectHighlightedCandidate, groupName: (String) -> String) = "Chooses the highlighted suggestion"
    }

    private object CandidateNext : Semantics<Effect.CandidateNext>(SideEffectClass.CANDIDATES, PrivacyClass.NONE) {
        override fun available(e: Effect.CandidateNext, c: EffectContext) = c.highlightedCandidate?.let { it < c.candidateCount - 1 } ?: false
        override fun describe(e: Effect.CandidateNext, groupName: (String) -> String) = "Highlights the next suggestion"
    }

    private object CandidatePrevious : Semantics<Effect.CandidatePrevious>(SideEffectClass.CANDIDATES, PrivacyClass.NONE) {
        override fun available(e: Effect.CandidatePrevious, c: EffectContext) = c.highlightedCandidate?.let { it > 0 } ?: false
        override fun describe(e: Effect.CandidatePrevious, groupName: (String) -> String) = "Highlights the previous suggestion"
    }
}

/** Everything an Effect type knows about itself. Defaults: no references, no checks, always available, never current. */
abstract class Semantics<E : Effect>(
    val sideEffect: SideEffectClass,
    val privacy: PrivacyClass,
    val role: EffectRole = EffectRole.ACTION,
    /** A successful run consumes ONE_SHOT states (they reset afterwards, D11): true for content-producing Effects. */
    val consumesOneShot: Boolean = false,
) {
    /** Ids this Effect refers to: checked for existence (VAL-002) and followed by reachability. */
    open fun references(e: E): List<Reference> = emptyList()
    /** Checks beyond existence, such as ranges or a value belonging to its state. */
    open fun problems(e: E, ix: WorkspaceIndex): List<Problem> = emptyList()
    /** Whether the Effect can run in this context; unavailable means the key is disabled and `trigger` refuses it. */
    open fun available(e: E, c: EffectContext): Boolean = true
    /** Whether running it would choose what is already current. Only meaningful for [EffectRole.CHOICE]. */
    open fun current(e: E, c: EffectContext): Boolean = false
    /** Shown when a user activates it while unavailable, so a refusal is never silent. */
    open fun unavailableNotice(e: E): String = "Not available here"
    /** Plain language for authors: no ids, no jargon. */
    abstract fun describe(e: E, groupName: (String) -> String): String
    open fun describe(e: E, groupName: (String) -> String, keyboardName: (String) -> String): String = describe(e, groupName)
}

/** An Effect type as authors choose it: its serial [name], a plain [title] and its parameters. */
data class EffectType(val name: String, val title: String, val params: List<EffectParam>)

data class EffectParam(val field: String, val label: String, val type: ParamType)

sealed interface ParamType {
    data object Text : ParamType
    data object Number : ParamType
    data class Choice(val values: List<String>) : ParamType
    /** Names another object of this kind; the editor offers a picker of existing ones. */
    data class Ref(val kind: RefKind) : ParamType
}

/** What an Effect changes. */
enum class SideEffectClass { TEXT, CURSOR, SELECTION, STATE, NAVIGATION, CANDIDATES, MEDIA, SYSTEM }

/** How an Effect touches the user's text or surroundings (SPEC §11). Policy, such as sensitive-field rules, keys off this. */
enum class PrivacyClass {
    /** Never touches field text. */
    NONE,
    /** Inserts text or content into the field (or asks the field to act). */
    WRITES_TEXT,
    /** Reads a bounded amount of text before the cursor (SEC-007). */
    READS_BEFORE_CURSOR,
    /** Produces sound or speech outside the field, and may also write text. */
    AUDIBLE,
}

/** CHOICE effects pick one option among several, so "selected" is meaningful; ACTION effects just act. */
enum class EffectRole { ACTION, CHOICE }

enum class RefKind(val noun: String) { STATE("state"), GROUP("group"), KEYBOARD("keyboard"), LANGUAGE_PROFILE("language profile"), ASSET("asset"), PAYLOAD("payload") }

data class Reference(val field: String, val kind: RefKind, val id: String)

data class Problem(val rule: String, val message: String)

/** What the runtime exposes to Effect semantics. Read-only; implemented by `KeyboardSession`. */
interface EffectContext {
    /** Groups compiled into the current keyboard. */
    val groupIds: Set<String>
    val keyboardIds: Set<String> get() = emptySet()
    val languageProfileIds: Set<String>
    val payloadIds: Set<String>
    fun asset(id: String): Asset?
    val stateValues: Map<String, String>
    val groupId: String
    val keyboardId: String get() = ""
    val languageProfileId: String?
    val candidateCount: Int
    val highlightedCandidate: Int?
    val editorIsMultiLine: Boolean
    fun editorAccepts(mimeType: String): Boolean
    /** Whether the phone has a voice-typing keyboard turned on (D50). */
    val voiceInputAvailable: Boolean get() = false
    /** A password or no-learning field: speech of any kind is off there (SEC-002). */
    val editorIsSensitive: Boolean get() = false
}
