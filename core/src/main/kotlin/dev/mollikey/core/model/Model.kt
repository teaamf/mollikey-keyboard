package dev.mollikey.core.model

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Editable configuration (SPEC §2). Pure data: no behavior may depend on an object's id or name (CORE-001). */
@Serializable
data class Workspace(
    /** Always written, so a file without it is known to come from version 1 (when it was left out as the default). */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.ALWAYS)
    val schemaVersion: Int = CURRENT_SCHEMA,
    val keyboards: List<Keyboard> = emptyList(),
    val groups: List<Group> = emptyList(),
    val groupVariants: List<GroupVariant> = emptyList(),
    val layouts: List<Layout> = emptyList(),
    val buttons: List<Button> = emptyList(),
    val effects: List<Effect> = emptyList(),
    val states: List<StateDef> = emptyList(),
    val assets: List<Asset> = emptyList(),
    val feedbackProfiles: List<FeedbackProfile> = emptyList(),
    val styleProfiles: List<StyleProfile> = emptyList(),
    val themes: List<Theme> = emptyList(),
    val payloads: List<CommunicationPayload> = emptyList(),
    val deliveryPolicies: List<DeliveryPolicy> = emptyList(),
    val languageProfiles: List<LanguageProfile> = emptyList(),
    val writingSystems: List<WritingSystem> = emptyList(),
    /**
     * D54, D57: the version of the built-ins this draft holds. When the app's are newer they replace the draft's,
     * except those the person changed ([editedBuiltIns]), and missing ones come back; the author's own objects are
     * never touched.
     */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.ALWAYS)
    val builtInVersion: Int = 0,
    /** D55: installed packs, each with the objects it owns (read-only). */
    val packs: List<InstalledPack> = emptyList(),
    /** D57: built-in objects ("KIND:id") the person changed: kept when the app's built-ins are refreshed; each restorable. */
    val editedBuiltIns: List<String> = emptyList(),
    /** Settings for the whole app, the top of every cascade (owner, 15 October): set once, overridable lower down. */
    val app: AppSettings = AppSettings(),
) {
    companion object {
        // 2: optional toolbar (D50). 3: per-property simultaneous state styles (D35), after legacy migration.
        const val SPARSE_VARIANT_STYLE_SCHEMA = 3
        const val CURRENT_SCHEMA = SPARSE_VARIANT_STYLE_SCHEMA
    }
}

/**
 * Interaction timing (SPEC §5). Sparse: every field is optional and cascades built-in defaults → Keyboard → Group →
 * Button, per field, like style and feedback. Ordinary keys therefore say only "REPEAT → DeleteBackward".
 */
@Serializable
data class InteractionTiming(
    val longPressMs: Long? = null,
    val doubleTapMs: Long? = null,
    val swipeMinDp: Float? = null,
    val touchSlopDp: Float? = null,
    val repeatInitialDelayMs: Long? = null,
    val repeatIntervalMs: Long? = null,
)

@Serializable
data class Keyboard(
    val id: String,
    val name: String? = null,
    val groupIds: List<String>,
    val stateIds: List<String> = emptyList(),
    val languageProfileId: String? = null,
    val feedbackProfileId: String? = null,
    val themeId: String? = null,
    val styleOverride: StyleProperties? = null,
    val interaction: InteractionTiming? = null,
    /**
     * The group shown in the bar above the keys when there is nothing to suggest (D50): an ordinary group of ordinary
     * keys (undo, paste, voice typing, settings...), authored and exported like any other. Null: no toolbar.
     */
    val toolbarGroupId: String? = null,
    /** Row height for this keyboard's groups, in dp, over the app's (owner, 15 October). Null: inherit. */
    val keyHeightDp: Float? = null,
    /**
     * D72: a steady bar shows every key of the toolbar all the time, ignoring when they are relevant: nothing appears or
     * disappears (for motor planning, e.g. a communication board). False: keys show only when they fit the moment.
     */
    val barSteady: Boolean = false,
)

/**
 * The app level of the cascades (owner, 15 October): what a person sets once for every keyboard. Each field is sparse
 * and is overridden by a keyboard, group or key that sets its own: key height by keyboard → group; feedback and timing
 * by keyboard → group → key, exactly as before, with this level between the built-in defaults and the keyboard.
 * Belongs to the person, not to a keyboard: single-keyboard export and packs never carry it.
 */
@Serializable
data class AppSettings(
    /** Height of a row of keys, in dp (the gap between rows is the layout's). Null: the built-in default. */
    val keyHeightDp: Float? = null,
    /** Space between keys, across and down, in dp, for every layout that doesn't set its own (D65). */
    val keySpacingDp: Float? = null,
    /** D66: a magnified preview of the pressed key above the finger (never in sensitive fields). Null: on (owner, D77). */
    val keyPreview: Boolean? = null,
    /** D67: capitals where a sentence starts, in fields that ask for them (never in sensitive fields). Null: on (owner, D77). */
    val autoCapitalize: Boolean? = null,
    /** G10: tapping Space twice after a word inserts ". " (never in sensitive fields). Null/false: off (opt-in). */
    val doubleSpacePeriod: Boolean? = null,
    /** Sparse feedback for every keyboard (haptic, its strength, key sound...). */
    val feedback: FeedbackProfile? = null,
    /** Sparse timing for every keyboard (long-press delay, repeat speed...). */
    val interaction: InteractionTiming? = null,
)

/**
 * D72: moments the keyboard can tell without reading what is typed (lengths and flags only, never text): the field is
 * empty; text is selected; something was just copied; a change that can be undone just happened (delete, cut, paste);
 * an undo just happened.
 */
enum class BarMoment { EMPTY_FIELD, TEXT_SELECTED, JUST_COPIED, AFTER_CHANGE, AFTER_UNDO }

enum class HorizontalDirection { LTR, RTL }

/** Physical directions, independent of the layout's reading direction. Null policy means free placement. */
enum class RowAlignment { LEFT, CENTRE, RIGHT }

@Serializable
data class Layout(
    val id: String,
    val rows: Int,
    val columns: Int,
    /** Gaps in dp; null: the app's key spacing, else the built-in 4 dp across and 6 dp down (D65). */
    val horizontalGap: Float? = null,
    val verticalGap: Float? = null,
    val padding: Float = 4f,
    val horizontalDirection: HorizontalDirection = HorizontalDirection.LTR,
    /** Integer horizontal subdivision. Refining scales every placement on this shared layout, never its pixels. */
    val columnScale: Int = 1,
    /** Ordinary new-key width in current columns. Null: one original, unrefined column. Authoring only. */
    val keyWidthUnit: Int? = null,
)

@Serializable
data class Placement(
    val buttonId: String,
    val row: Int,
    val column: Int,
    val rowSpan: Int = 1,
    val columnSpan: Int = 1,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val background: String? = null,
)

@Serializable
data class Group(
    val id: String,
    val name: String? = null,
    val layoutId: String,
    val placements: List<Placement>,
    val feedbackProfileId: String? = null,
    /** Sparse feedback for the keys of this group, on top of its profile; never edits a profile (D38). */
    val feedbackOverride: FeedbackProfile? = null,
    val styleProfileId: String? = null,
    val styleOverride: StyleProperties? = null,
    val interaction: InteractionTiming? = null,
    /** Row height for this group, in dp, over the keyboard's and the app's. Null: inherit. */
    val keyHeightDp: Float? = null,
    /** Optional authoring policy, applied after successful edits; existing/free-form rows have no entry. */
    val rowAlignments: Map<Int, RowAlignment> = emptyMap(),
)

@Serializable
data class VariantOverride(
    val buttonId: String,
    val replaceWithButtonId: String? = null,
    val trigger: Trigger? = null,
    val effectId: String? = null,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val stepDistanceDp: Float? = null,
)

@Serializable
data class GroupVariant(
    val id: String,
    val name: String? = null,
    val baseGroupId: String,
    val overrides: List<VariantOverride>,
)

/**
 * TAP fires on release. LONG_PRESS fires once after its threshold. REPEAT fires after an initial delay and then at an
 * interval while held, stopping on release or cancel. A drag step fires for each threshold crossed on its axis.
 */
enum class Trigger(val stepDirection: CursorDirection? = null) {
    TAP, LONG_PRESS, DOUBLE_TAP, REPEAT, SWIPE_UP, SWIPE_DOWN, SWIPE_LEFT, SWIPE_RIGHT,
    DRAG_STEP_UP(CursorDirection.UP), DRAG_STEP_DOWN(CursorDirection.DOWN),
    DRAG_STEP_LEFT(CursorDirection.LEFT), DRAG_STEP_RIGHT(CursorDirection.RIGHT),
}

@Serializable
data class Binding(
    val trigger: Trigger,
    val effectId: String,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val stepDistanceDp: Float? = null,
) {
    companion object {
        const val DEFAULT_STEP_DISTANCE_DP = 12f
        val STEP_DISTANCE_RANGE = 1f..400f
    }
}

@Serializable
data class Presentation(
    val text: String? = null,
    val iconAssetId: String? = null,
    val imageAssetId: String? = null,
    val contentDescription: String? = null,
    /** D54: a symbol from MolliKey's set ([KeySymbols]), drawn instead of [text] in the key's text colour. */
    val symbol: String? = null,
) {
    /**
     * What a screen reader says for this key: its description, else its visible text. One rule for the IME's
     * accessibility nodes and the editor's "Spoken as" line. (Not serialized: it has no backing field.)
     */
    val spokenLabel: String? get() = contentDescription?.takeIf { it.isNotBlank() } ?: text?.takeIf { it.isNotBlank() }
        ?: symbol?.let { KeySymbols.spoken(it) }

    /** This presentation with [override]'s set fields on top: a state variant overrides only what differs (D35). */
    fun overriddenBy(override: Presentation?): Presentation = if (override == null) this else Presentation(
        text = override.text ?: text, iconAssetId = override.iconAssetId ?: iconAssetId,
        imageAssetId = override.imageAssetId ?: imageAssetId, contentDescription = override.contentDescription ?: contentDescription,
        symbol = override.symbol ?: symbol,
    )
}

@Serializable
data class StateCondition(val stateId: String, val value: String)

@Serializable
data class StateVariant(
    @SerialName("when") val condition: StateCondition,
    /**
     * Further conditions that must all hold too, so variants can be made mutually exclusive instead of ordered (D35).
     * A plain conjunction of `state = value` tests, by design: there is no OR, NOT, comparison or expression language.
     */
    val andWhen: List<StateCondition> = emptyList(),
    val presentation: Presentation? = null,
    val bindings: List<Binding>? = null,
    val styleOverride: StyleProperties? = null,
) {
    /** Every condition of this variant; it applies only while all of them hold. */
    val conditions: List<StateCondition> get() = listOf(condition) + andWhen

    /**
     * Whether this variant and [other] can apply at the same time: for every state constrained by both, their required
     * values are compatible (equal). States named by only one of them don't matter, since any value can hold there.
     * Assumes each variant names a state at most once (VAL-008).
     */
    fun overlaps(other: StateVariant): Boolean =
        conditions.none { a -> other.conditions.any { b -> b.stateId == a.stateId && b.value != a.value } }
}

@Serializable
data class Button(
    val id: String,
    val name: String? = null,
    val presentation: Presentation = Presentation(),
    val bindings: List<Binding> = emptyList(),
    val stateVariants: List<StateVariant> = emptyList(),
    val feedbackProfileId: String? = null,
    val feedbackOverride: FeedbackProfile? = null,
    val styleProfileId: String? = null,
    val styleOverride: StyleProperties? = null,
    val interaction: InteractionTiming? = null,
    /**
     * D72: when this key, placed in a keyboard's bar (its toolbar group), is shown: in any of these moments. Null:
     * always (pinned, e.g. More). Empty: never in the bar itself, only under More. Ignored on a steady bar and elsewhere.
     */
    val barWhen: List<BarMoment>? = null,
)

enum class StateLifetime { STICKY, ONE_SHOT }

@Serializable
data class StateDef(
    val id: String,
    val values: List<String>,
    val initial: String,
    val lifetime: StateLifetime = StateLifetime.STICKY,
    val resetValue: String? = null,
    /**
     * D67: the value this state takes where a sentence starts, when the app's auto-capitalisation is on and the field
     * asks for sentence capitals (for example, a letter-case state: its upper value). Null: auto-capitalisation leaves it alone.
     */
    val sentenceStartValue: String? = null,
)

enum class AssetType { IMAGE, AUDIO, ICON }

@Serializable
data class Asset(
    val id: String,
    val type: AssetType,
    val mimeType: String,
    /** "builtin/…" (in the app), "user/…" (a MolliKey-owned copy of a user file, D40), or a legacy store path. */
    val path: String,
    val name: String? = null,
    /** SHA-256 of an owned file's content: integrity for storage and packages, never identity. */
    val sha256: String? = null,
    val size: Long? = null,
) {
    val isUserFile get() = path.startsWith("user/")
}

enum class HapticStrength { LIGHT, MEDIUM, STRONG }

/** What spoken feedback says for a key. DESCRIPTION and LABEL fall back to each other; CUSTOM_TEXT says `speakText`. */
enum class SpokenFeedbackSource { DESCRIPTION, LABEL, CUSTOM_TEXT }

/**
 * All fields optional: profiles and overrides are sparse (STYLE-004). The fields form independent channels (D38):
 * visual [pressHighlight]; haptic [haptic], [hapticStrength]; audio [sound], [soundAssetId]; spoken [speak],
 * [spokenSource], [speakText]. Only what MolliKey executes is modelled (no volume or vibration patterns).
 */
@Serializable
data class FeedbackProfile(
    val id: String = "",
    /** Shown in the editor; overrides have none. */
    val name: String? = null,
    val haptic: Boolean? = null,
    val hapticStrength: HapticStrength? = null,
    val sound: Boolean? = null,
    /** AUDIO asset played as the key sound when [sound] is on; absent means "inherit" (finally the system key click). */
    val soundAssetId: String? = null,
    /**
     * True: play the system key click even if a parent layer chose a sound file. Absent means "inherit", so a sparse
     * layer can clear an inherited file, which [soundAssetId] alone can't express. Set it or [soundAssetId], not both (VAL-026).
     */
    val systemClick: Boolean? = null,
    val speak: Boolean? = null,
    /** What is spoken when [speak] is on (default DESCRIPTION: the key's description, else its label). */
    val spokenSource: SpokenFeedbackSource? = null,
    /** The words spoken for CUSTOM_TEXT. */
    val speakText: String? = null,
    val pressHighlight: Boolean? = null,
)

@Serializable
data class StyleProperties(
    val background: String? = null,
    val foreground: String? = null,
    val fontSizeSp: Float? = null,
    val fontWeight: Int? = null,
    val cornerRadiusDp: Float? = null,
    val borderWidthDp: Float? = null,
    val borderColor: String? = null,
    val paddingDp: Float? = null,
) {
    /** Combine sparse assignments without copying any inherited value into the result. */
    fun overriddenBy(override: StyleProperties) = StyleProperties(
        background = override.background ?: background, foreground = override.foreground ?: foreground,
        fontSizeSp = override.fontSizeSp ?: fontSizeSp, fontWeight = override.fontWeight ?: fontWeight,
        cornerRadiusDp = override.cornerRadiusDp ?: cornerRadiusDp, borderWidthDp = override.borderWidthDp ?: borderWidthDp,
        borderColor = override.borderColor ?: borderColor, paddingDp = override.paddingDp ?: paddingDp,
    )
}

@Serializable
data class StyleProfile(
    val id: String,
    val name: String? = null,
    val normal: StyleProperties = StyleProperties(),
    val pressed: StyleProperties? = null,
    val selected: StyleProperties? = null,
    val disabled: StyleProperties? = null,
)

@Serializable
data class Theme(
    val id: String,
    val name: String? = null,
    val keyboardStyleId: String? = null,
    val groupStyleId: String? = null,
    val buttonStyleId: String? = null,
    val popupStyleId: String? = null,
    val candidateStyleId: String? = null,
)

@Serializable
data class CommunicationPayload(
    val id: String,
    val text: String? = null,
    val imageAssetId: String? = null,
    val audioAssetId: String? = null,
    val deliveryPolicyId: String? = null,
)

@Serializable
data class DeliveryPolicy(
    val id: String,
    val playAudio: Boolean = false,
    val speakText: Boolean = false,
    val commitText: Boolean = false,
    val commitImage: Boolean = false,
    /** Send the payload's recording into the app, as a picture is sent (D44); playing it aloud is [playAudio]. */
    val commitAudio: Boolean = false,
    /**
     * Type the payload's words only when the app refused the picture or recording (D44). An explicit, author-chosen
     * fallback: without it a refused file is reported and nothing is typed (D13).
     */
    val textIfMediaRefused: Boolean = false,
)

/** RULES (D53): the language's own [LanguageProfile.rules] are the input method; no code per script. */
enum class InputMethodKind { DIRECT, PINYIN, ROMAJI_KANA, HANGUL_2SET, RULES }

/**
 * D55: a pack installed into this workspace: what it is, its licence and credit (shown to the person), and the objects
 * it brought ("KIND:id"), which stay read-only and go when it is removed. [wordLanguages]: its word lists (kept as files).
 */
@Serializable
data class InstalledPack(
    val id: String,
    val name: String,
    val version: Int,
    val licence: String,
    val attribution: String? = null,
    val description: String? = null,
    val objects: List<String> = emptyList(),
    val wordLanguages: List<String> = emptyList(),
    /** D60: the input method dictionaries it brought ("pinyin"), kept as files beside its word lists. */
    val lexicons: List<String> = emptyList(),
    /** Immutable word/dictionary payload in this installation. Null reads the pre-snapshot storage layout. */
    val payloadDigest: String? = null,
)

/** A stored pack payload reachable from the draft, activation or undo/redo. Null digest is the legacy directory. */
data class PackPayloadRef(val packId: String, val digest: String?)

val InstalledPack.payloadRef: PackPayloadRef get() = PackPayloadRef(id, payloadDigest)

/** "Typing [from] writes [to]" (D53). */
@Serializable
data class TextRule(val from: String, val to: String)

@Serializable
data class LanguageProfile(
    val id: String,
    val language: String,
    val writingSystemIds: List<String> = emptyList(),
    val inputMethod: InputMethodKind = InputMethodKind.DIRECT,
    /** Shown in the editor. */
    val name: String? = null,
    /** The input method when [inputMethod] is RULES (D53): data, carried with the language in copies, files and packs. */
    val rules: List<TextRule> = emptyList(),
)

enum class TextDirection { LTR, RTL, AUTO }

@Serializable
data class WritingSystem(val id: String, val script: String, val textDirection: TextDirection = TextDirection.LTR, val name: String? = null)

/**
 * Commands the host editor performs. [isHostCommand] kinds are carried out entirely by the editor:
 * - UNDO and REDO use the editor's own history; MolliKey never records text or keeps an undo stack (D32). Not the
 *   authoring undo of keyboard designs (ConfigurationService.undo, D46): the two are separate and stay so;
 * - COPY, CUT and PASTE use the editor's own selection and the system clipboard; MolliKey never reads, writes, keeps,
 *   logs or reports clipboard content (D33, ClipboardPolicy).
 */
enum class EditorActionKind(val isHostCommand: Boolean = false) {
    ENTER, DONE, GO, SEARCH, SEND, NEXT, PREVIOUS,
    UNDO(true), REDO(true), COPY(true), CUT(true), PASTE(true),
}

/**
 * Cursor movement with the editor's own directional semantics: LEFT/RIGHT are visual, UP/DOWN move by line
 * (not by a character count), START/END go to the start/end of the whole text.
 */
enum class CursorDirection { LEFT, RIGHT, UP, DOWN, START, END }

/** SPEC §8. Serialized with a "type" discriminator. */
@Serializable
sealed class Effect {
    abstract val id: String

    @Serializable @SerialName("CommitText")
    data class CommitText(override val id: String, val text: String) : Effect()

    @Serializable @SerialName("SendInputToken")
    data class SendInputToken(override val id: String, val token: String) : Effect()

    @Serializable @SerialName("DeleteBackward")
    data class DeleteBackward(override val id: String) : Effect()

    @Serializable @SerialName("EditorAction")
    data class EditorAction(override val id: String, val action: EditorActionKind) : Effect()

    @Serializable @SerialName("SetState")
    data class SetState(override val id: String, val stateId: String, val value: String) : Effect()

    @Serializable @SerialName("SetStateAndReset")
    data class SetStateAndReset(override val id: String, val stateId: String, val value: String, val resetStateId: String) : Effect()

    @Serializable @SerialName("ToggleState")
    data class ToggleState(override val id: String, val stateId: String) : Effect()

    @Serializable @SerialName("Navigate")
    data class Navigate(override val id: String, val groupId: String) : Effect()

    /** Return to the current keyboard's first group; lets shared groups offer a generic "back". */
    @Serializable @SerialName("NavigateHome")
    data class NavigateHome(override val id: String) : Effect()

    @Serializable @SerialName("ShowPopup")
    data class ShowPopup(override val id: String, val groupId: String) : Effect()

    @Serializable @SerialName("SetInputMethod")
    data class SetInputMethod(override val id: String, val languageProfileId: String) : Effect()

    @Serializable @SerialName("SetKeyboard")
    data class SetKeyboard(override val id: String, val keyboardId: String) : Effect()

    @Serializable @SerialName("DeliverAsset")
    data class DeliverAsset(override val id: String, val assetId: String) : Effect()

    @Serializable @SerialName("DeliverCommunicationPayload")
    data class DeliverCommunicationPayload(override val id: String, val payloadId: String) : Effect()

    @Serializable @SerialName("SwitchInputMethod")
    data class SwitchInputMethod(override val id: String) : Effect()

    /** Move the cursor; any composition is finished first. */
    @Serializable @SerialName("MoveCursor")
    data class MoveCursor(override val id: String, val direction: CursorDirection) : Effect()

    /**
     * Move the selection's moving end (its extent) in [direction]; the anchor stays where it is. From a collapsed
     * cursor this starts a selection. Same directional semantics as [MoveCursor].
     */
    @Serializable @SerialName("ExtendSelection")
    data class ExtendSelection(override val id: String, val direction: CursorDirection) : Effect()

    /** Select the whole text of the field. */
    @Serializable @SerialName("SelectAll")
    data class SelectAll(override val id: String) : Effect()

    /**
     * Hand over to the phone's voice-typing keyboard (D50). MolliKey itself never listens: the phone's own voice
     * keyboard does, and returns to MolliKey when it is done. Unavailable when the phone has none turned on.
     */
    @Serializable @SerialName("VoiceInput")
    data class VoiceInput(override val id: String) : Effect()

    /** Show the bar's tools panel in the keyboard: every tool, and which are in the bar (D54). */
    @Serializable @SerialName("ShowTools")
    data class ShowTools(override val id: String) : Effect()

    /** Open the MolliKey app, to change keyboards and settings (D50). */
    @Serializable @SerialName("OpenMolliKey")
    data class OpenMolliKey(override val id: String) : Effect()

    /** Commit candidate [index] (0-based) of the current composition. */
    @Serializable @SerialName("SelectCandidate")
    data class SelectCandidate(override val id: String, val index: Int) : Effect()

    /** Commit the highlighted candidate. */
    @Serializable @SerialName("SelectHighlightedCandidate")
    data class SelectHighlightedCandidate(override val id: String) : Effect()

    /** Move the candidate highlight to the next candidate. The list is continuous (it scrolls), so there are no pages. */
    @Serializable @SerialName("CandidateNext")
    data class CandidateNext(override val id: String) : Effect()

    /** Move the candidate highlight to the previous candidate. */
    @Serializable @SerialName("CandidatePrevious")
    data class CandidatePrevious(override val id: String) : Effect()

}
