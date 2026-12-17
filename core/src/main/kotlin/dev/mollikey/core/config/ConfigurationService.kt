package dev.mollikey.core.config

import dev.mollikey.core.compile.CompiledBundle
import dev.mollikey.core.edit.Usage
import dev.mollikey.core.edit.StyleLook
import dev.mollikey.core.edit.StyleUsage
import dev.mollikey.core.edit.StyleUser
import dev.mollikey.core.edit.ThemeSlot
import dev.mollikey.core.edit.FeedbackUsage
import dev.mollikey.core.edit.FeedbackUser
import dev.mollikey.core.edit.LanguageUsage
import dev.mollikey.core.edit.AssetUsage
import dev.mollikey.core.edit.TimingTarget
import dev.mollikey.core.model.InputMethodKind
import dev.mollikey.core.model.TextDirection
import dev.mollikey.core.model.Effect
import dev.mollikey.core.model.FeedbackProfile
import dev.mollikey.core.model.StateCondition
import dev.mollikey.core.model.StateLifetime
import dev.mollikey.core.model.StateVariant
import dev.mollikey.core.model.StyleProperties
import dev.mollikey.core.model.ObjectRef
import dev.mollikey.core.model.Placement
import dev.mollikey.core.model.Trigger
import dev.mollikey.core.model.Workspace
import dev.mollikey.core.validation.ValidationReport

/**
 * The only way in or out of configuration ("configuration as a service", Pragmatic Programmer tips 48 and 55).
 * Callers never touch storage, the codec, the compiler or the validator. Every write validates, drafts and
 * activations have a single writer, and consumers are told when the active configuration changes.
 * Local and offline by design: remote or managed sources, if ever added, are adapters behind this interface.
 */
interface ConfigurationService {
    // --- Queries ------------------------------------------------------------------------------------------------

    /** The configuration the keyboard uses now: the active generation, a verified fallback, or the built-ins. */
    fun active(): ActiveConfiguration

    /** The editable draft as text, exactly as the author left it. Throws IOException if the saved file cannot be read. */
    fun draftJson(): String

    /** The draft decoded, compiled and validated, for previews and editors. */
    fun draft(): DraftState

    /** Read the current draft without writing an automatic upgrade. */
    fun inspectDraft(): DraftState

    /** Compare this exact saved editor snapshot with the generation the keyboard actually loaded. */
    fun draftPublication(draft: DraftState): DraftPublication

    /** Checks text without saving it. */
    fun check(json: String): CheckResult

    /** Where a button is used in the draft (REL-007). */
    fun usage(buttonId: String): Usage?

    /** Where each resolved style/feedback value comes from, optionally at a specific placement (STYLE-005). */
    fun explain(keyboardId: String, groupId: String, buttonId: String, position: Pair<Int, Int>? = null): Map<String, String>

    // --- Commands: each returns a result; none throws for invalid input or storage failure --------------------------

    /** Stores the author's text as the draft, valid or not, so work in progress is never lost. */
    fun saveDraftJson(json: String): CheckResult

    /** Applies a change to the draft only if the result is still activatable. */
    fun edit(change: (Workspace) -> Workspace): EditResult

    fun setLabel(buttonId: String, text: String?, description: String?): EditResult
    fun setStyle(buttonId: String, background: String?, foreground: String?): EditResult

    /**
     * Change what [trigger] on a key does: [effect] (its id is ignored; an equivalent existing Effect is reused), or
     * nothing when null. Rejected, and not saved, if the result would not validate.
     */
    fun setInteractionBinding(buttonId: String, trigger: Trigger, effect: Effect?, stepDistanceDp: Float? = null): EditResult

    /** Remove what [trigger] on a key does. Rejected, and not saved, if the key would then be invalid. */
    fun removeInteractionBinding(buttonId: String, trigger: Trigger): EditResult

    /**
     * One keyboard of the draft with the transitive closure of everything it needs, as a package file's text (D34).
     * Other keyboards, including ones that share its groups, are not included.
     */
    fun exportKeyboard(keyboardId: String): ExportResult

    /**
     * Merge a keyboard package into the draft: conflicting ids are renamed and every reference rewritten, identical
     * objects with the same id are reused, and nothing existing is modified. Checked like any edit (the whole result
     * must validate) and saved to the draft only; never activated.
     */
    fun importKeyboard(packageJson: String): ImportResult

    // --- Keyboard-level editing: each command changes one relationship; referenced objects are never modified -------

    /** A new keyboard starting at [startGroupId]; its id is derived from [name] (see `EditResult.Applied.createdId`). */
    fun createKeyboard(name: String, startGroupId: String, declareNeededStates: Boolean = false): EditResult
    fun renameKeyboard(keyboardId: String, name: String): EditResult
    /** Refused with the list of states if the group uses undeclared ones, unless [declareNeededStates]. */
    fun addGroupToKeyboard(keyboardId: String, groupId: String, declareNeededStates: Boolean = false): EditResult
    /** Membership only: the group stays in the configuration. Removing the starting group needs [newStartGroupId]. */
    fun removeGroupFromKeyboard(keyboardId: String, groupId: String, newStartGroupId: String? = null): EditResult
    fun setInitialGroup(keyboardId: String, groupId: String): EditResult
    fun addStateToKeyboard(keyboardId: String, stateId: String): EditResult
    /** Refused, naming the keys that use it, while anything in the keyboard still uses the state. */
    fun removeStateFromKeyboard(keyboardId: String, stateId: String): EditResult
    fun setLanguageProfile(keyboardId: String, languageProfileId: String?): EditResult
    fun setFeedbackProfile(keyboardId: String, feedbackProfileId: String?): EditResult
    fun setTheme(keyboardId: String, themeId: String?): EditResult
    /** D72: whether the bar keeps its own tools/copies in place instead of swapping live suggestions under the finger. */
    fun setKeyboardBarSteady(keyboardId: String, steady: Boolean): EditResult

    // --- Group, layout and placement editing: placements are addressed through their group and a cell -------------

    /** A new group on an existing layout, with [firstButtonId] at the top left (a group needs at least one key). */
    fun createGroup(name: String, layoutId: String, firstButtonId: String): EditResult
    fun renameGroup(groupId: String, name: String): EditResult
    /** Use another existing layout for this group only; refused if a key would fall outside it. */
    fun setGroupLayout(groupId: String, layoutId: String): EditResult
    fun createLayout(rows: Int, columns: Int): EditResult
    /** Give the group its own copy of its layout ("Create independent copy"). */
    fun copyLayoutForGroup(groupId: String): EditResult
    /** Change a shared layout's size ("Edit shared layout"): affects every group using it. */
    fun resizeLayout(layoutId: String, rows: Int, columns: Int): EditResult
    /** Post-edit row policy; null leaves the saved positions free. Directions are physical, including RTL. */
    fun setRowAlignment(groupId: String, rows: Set<Int>, alignment: dev.mollikey.core.model.RowAlignment?): EditResult
    /** Null width inserts an ordinary key; an explicit span retains precise/imported geometry. */
    fun addPlacement(groupId: String, buttonId: String, row: Int, column: Int, rowSpan: Int = 1, columnSpan: Int? = null): EditResult
    fun removePlacement(groupId: String, row: Int, column: Int): EditResult
    fun movePlacement(groupId: String, row: Int, column: Int, toRow: Int, toColumn: Int): EditResult
    fun resizePlacement(groupId: String, row: Int, column: Int, rowSpan: Int, columnSpan: Int): EditResult
    /** Visual half-step sizing, including atomic lattice refinement when the requested half-column is needed. */
    fun resizePlacementHalfColumns(groupId: String, row: Int, column: Int, rowSpan: Int, halfColumns: Int): EditResult
    /** Use a selected key as this shared grid's ordinary new-key width; positions stay unchanged. */
    fun useKeyWidthAsUnit(groupId: String, row: Int, column: Int): EditResult
    fun resetGridKeyWidthUnit(layoutId: String): EditResult
    fun swapPlacements(groupId: String, row: Int, column: Int, otherRow: Int, otherColumn: Int): EditResult
    fun replacePlacementButton(groupId: String, row: Int, column: Int, buttonId: String): EditResult
    /** Apply one resting colour to the selected occurrences. Null clears their overrides. */
    fun setPlacementBackground(groupId: String, expected: Set<Placement>, background: String?): EditResult
    /** Remove all selected occurrences from [groupId] atomically, keeping at least one key in the group. */
    fun removePlacements(groupId: String, expected: Set<Placement>): EditResult

    // --- Group variants (D41): sparse per-key replacements and binding overrides over a base group ----------------

    fun createGroupVariant(name: String, baseGroupId: String): EditResult
    fun renameGroupVariant(variantId: String, name: String): EditResult
    fun setVariantButtonReplacement(variantId: String, buttonId: String, replaceWithButtonId: String?): EditResult
    fun setVariantBindingOverride(variantId: String, buttonId: String, trigger: Trigger, effect: Effect?, stepDistanceDp: Float? = null): EditResult
    fun deleteGroupVariant(variantId: String): EditResult

    /** Groups used only as pop-ups (inferred from references), so keyboard group pickers can leave them out. */
    fun popupOnlyGroups(): Set<String>

    /** Groups using [layoutId]: "Used by N groups". */
    fun groupsUsingLayout(layoutId: String): List<String>

    /** The draft compiled with a temporary keyboard that shows [groupId], for the editor's preview; never saved. */
    fun groupPreview(groupId: String): GroupPreview?

    // --- Button presentation, style and feedback: separate concerns, each edited on the shared Button ---------------

    /** A new key showing [text] (it does nothing until an interaction is added). */
    fun createButton(text: String): EditResult
    /** What the key shows: text, icon, image and spoken description together (empty = none). Validated (VAL-015/024). */
    fun setButtonPresentation(buttonId: String, text: String?, iconAssetId: String?, imageAssetId: String?, description: String?): EditResult
    fun setButtonStyleProfile(buttonId: String, styleProfileId: String?): EditResult
    /** A sparse per-key style override; it never clones or edits a StyleProfile. */
    fun setButtonStyleOverride(buttonId: String, override: StyleProperties): EditResult
    fun removeButtonStyleOverride(buttonId: String): EditResult
    /** A sparse per-key feedback override; the keyboard's and group's profiles are never edited. */
    fun setButtonFeedbackOverride(buttonId: String, override: FeedbackProfile): EditResult
    fun removeButtonFeedbackOverride(buttonId: String): EditResult

    // --- Shared styles (D37): profiles are reusable bases, themes hold references, overrides are local -------------

    /** A new, empty StyleProfile; [EditResult.Applied.createdId] names it. */
    fun createStyleProfile(name: String): EditResult
    fun renameStyleProfile(profileId: String, name: String): EditResult
    /** "Edit shared style": changes [look] of the profile for every user; other looks are untouched. */
    fun setStyleProfileLook(profileId: String, look: StyleLook, props: StyleProperties): EditResult
    /** "Create independent copy" for one user: copies its profile and repoints only that user. */
    fun detachStyle(user: StyleUser): EditResult
    /** Who uses a profile: keys, groups, theme slots, and the keyboards that reach it. */
    fun styleUsage(profileId: String): StyleUsage?
    /** The same for every profile at once (one dependency closure per keyboard), for screens listing many styles. */
    fun styleUsages(): Map<String, StyleUsage>
    fun createTheme(name: String): EditResult
    fun renameTheme(themeId: String, name: String): EditResult
    /** Which profile one theme slot refers to; the profile itself is not changed. */
    fun setThemeStyle(themeId: String, slot: ThemeSlot, profileId: String?): EditResult
    /** A copy of the theme with the same references (profiles stay shared). */
    fun copyTheme(themeId: String): EditResult
    fun setGroupStyleProfile(groupId: String, profileId: String?): EditResult
    /** Sparse override for the keys of a group (null removes it). */
    fun setGroupStyleOverride(groupId: String, override: StyleProperties?): EditResult
    /** Sparse override for every key of a keyboard (null removes it). */
    fun setKeyboardStyleOverride(keyboardId: String, override: StyleProperties?): EditResult

    // --- Shared feedback (D38): profiles say how keys respond; overrides are sparse and local ---------------------

    fun createFeedbackProfile(name: String): EditResult
    fun renameFeedbackProfile(profileId: String, name: String): EditResult
    /** "Edit shared feedback": changes the profile for every keyboard, group and key using it. */
    fun setFeedbackProfileSettings(profileId: String, settings: FeedbackProfile): EditResult
    /** "Create independent copy" for one user: copies its profile and repoints only that user. */
    fun detachFeedback(user: FeedbackUser): EditResult
    /** Which profile a keyboard, group or key refers to (null = inherit); never edits a profile. */
    fun setFeedbackProfileFor(user: FeedbackUser, profileId: String?): EditResult
    /** Sparse override for the keys of a group (null removes it). */
    fun setGroupFeedbackOverride(groupId: String, override: FeedbackProfile?): EditResult
    fun feedbackUsages(): Map<String, FeedbackUsage>

    // --- Language (D39): profiles, writing systems and the input method engine are independent -----------------

    fun createLanguageProfile(name: String, languageTag: String): EditResult
    fun renameLanguageProfile(profileId: String, name: String): EditResult
    fun setLanguageTag(profileId: String, languageTag: String): EditResult
    /** In order; the first decides text direction. */
    fun setWritingSystems(profileId: String, writingSystemIds: List<String>): EditResult
    /** Which engine interprets input tokens; never rewrites Buttons or Effects. */
    fun setInputMethod(profileId: String, method: InputMethodKind): EditResult
    /** D55: install (or update) a pack from its file; read-only. Undoable like any change. */
    fun installPack(bytes: ByteArray): PackResult
    /** D55: remove an installed pack; what your own things still use stays, as yours. */
    fun removePack(packId: String): EditResult
    /** D57: put one built-in back as the app ships it (and any built-in parts it needs that are gone). Undoable. */
    fun restoreOriginal(ref: dev.mollikey.core.model.ObjectRef): EditResult
    /** D57: the built-ins the person has changed (each can be restored). */
    fun editedBuiltIns(): Set<dev.mollikey.core.model.ObjectRef>
    /** Objects that are read-only in the editor: installed packs' (D55). Built-ins are editable (D57). */
    fun readOnlyObjects(): Set<dev.mollikey.core.model.ObjectRef>
    /** D54: [keyboardId]'s bar, in order: each key with the catalog tool it is (null for a key of one's own). */
    fun barTools(keyboardId: String): List<Pair<String, dev.mollikey.core.model.BarTools.Tool?>>
    /**
     * D54: add a tool to [keyboardId]'s bar, from the keyboard's tools panel. A built-in keyboard first becomes the
     * person's own (sharing its groups); the result's createdId is the keyboard that now has the tool.
     */
    fun addBarTool(keyboardId: String, toolKey: String): EditResult
    /** D54: take the tool at [position] out of [keyboardId]'s bar (createdId as for [addBarTool]). */
    fun removeBarTool(keyboardId: String, position: Int): EditResult
    /** D54, D57: put every built-in back as the app ships it (your changes to them are undone; missing ones return). Undoable. */
    fun restoreBuiltIns(): EditResult
    /** D54: a key shows a symbol from MolliKey's set instead of its words, or (null) its words again. */
    fun setKeySymbol(buttonId: String, symbol: String?): EditResult
    /** D53: the rules of a "Your rules" language. */
    fun setLanguageRules(profileId: String, rules: List<dev.mollikey.core.model.TextRule>): EditResult
    /** "Create independent copy" for one keyboard's starting language. */
    fun detachLanguage(keyboardId: String): EditResult
    fun languageUsages(): Map<String, LanguageUsage>
    fun createWritingSystem(name: String, script: String, direction: TextDirection): EditResult
    fun setWritingSystemDirection(writingSystemId: String, direction: TextDirection): EditResult

    // --- Assets (D40): MolliKey-owned files described by metadata records ------------------------------------------

    /** Ingest a picked file: checked from its bytes, copied into MolliKey's store, then described by a new asset. */
    fun addAsset(name: String, bytes: ByteArray): EditResult
    fun renameAsset(assetId: String, name: String): EditResult
    /** "Replace shared file…": new content for every user of the asset (same type). */
    fun replaceAssetFile(assetId: String, bytes: ByteArray): EditResult
    /** "Create independent copy": a separate asset with its own copy of the file. */
    fun copyAsset(assetId: String): EditResult
    /** Refused while referenced; otherwise removes the record and its owned file. */
    fun deleteAsset(assetId: String): EditResult
    fun assetUsages(): Map<String, AssetUsage>
    /** The bytes of an asset's owned file (for previews and export). */
    fun assetBytes(assetId: String): ByteArray?
    /** A self-contained keyboard archive: configuration plus every owned file it uses. */
    fun exportKeyboardArchive(keyboardId: String): ArchiveExport
    /** Verify, store the files, merge, validate and save to the draft; never activates. Accepts JSON packages too. */
    fun importKeyboardArchive(bytes: ByteArray): ImportResult

    // --- Visual editor v1 completion (D41) ----------------------------------------------------------------------

    /** Gaps and padding of a shared layout, in dp; every group using it changes. */
    fun setLayoutSpacing(layoutId: String, horizontalGap: Float?, verticalGap: Float?, padding: Float): EditResult
    fun setLayoutDirection(layoutId: String, direction: dev.mollikey.core.model.HorizontalDirection): EditResult
    // --- The app level and row height (D62): set once for every keyboard, overridable by a keyboard or group ------

    /** D67: capitals where a sentence starts (null: off). */
    fun setAppAutoCapitalize(on: Boolean?): EditResult
    /** G10: double-space inserts ". " after a word (null/false: off, opt-in). */
    fun setAppDoubleSpacePeriod(on: Boolean?): EditResult
    /** D66: a magnified preview of the pressed key (null: off). */
    fun setAppKeyPreview(on: Boolean?): EditResult
    /** Space between keys in dp for every layout without its own gaps (null: the built-in 4/6 dp). D65. */
    fun setAppKeySpacing(dp: Float?): EditResult
    /** Row height in dp for every keyboard (null: the built-in default). */
    fun setAppKeyHeight(dp: Float?): EditResult
    /** Row height in dp for one keyboard (null: the app's). */
    fun setKeyboardKeyHeight(keyboardId: String, dp: Float?): EditResult
    /** Row height in dp for one group (null: the keyboard's or the app's). */
    fun setGroupKeyHeight(groupId: String, dp: Float?): EditResult
    /** Sparse feedback for every keyboard (null removes it). */
    fun setAppFeedback(feedback: FeedbackProfile?): EditResult
    /** Sparse timing for every keyboard (null removes it). */
    fun setAppInteraction(timing: dev.mollikey.core.model.InteractionTiming?): EditResult

    /** Sparse interaction timing for a keyboard, group or key (null fields inherit). */
    fun setInteractionTiming(target: TimingTarget, timing: dev.mollikey.core.model.InteractionTiming): EditResult
    fun createPayload(text: String?, imageAssetId: String?, audioAssetId: String?, deliveryPolicyId: String?): EditResult
    fun setPayload(payloadId: String, text: String?, imageAssetId: String?, audioAssetId: String?, deliveryPolicyId: String?): EditResult
    fun createDeliveryPolicy(playAudio: Boolean, speakText: Boolean, commitText: Boolean, commitImage: Boolean,
                             commitAudio: Boolean = false, textIfMediaRefused: Boolean = false): EditResult
    fun setDeliveryPolicy(policyId: String, playAudio: Boolean, speakText: Boolean, commitText: Boolean, commitImage: Boolean,
                          commitAudio: Boolean = false, textIfMediaRefused: Boolean = false): EditResult
    fun deleteDeliveryPolicy(policyId: String): EditResult

    // --- States and state variants (D35): definitions, variants and runtime values are kept apart ------------------

    /** A new state: its values, initial value and lifetime (STICKY, or ONE_SHOT with an optional reset value). */
    fun createState(id: String, values: List<String>, initial: String, lifetime: StateLifetime, resetValue: String? = null): EditResult
    fun setStateInitial(stateId: String, value: String): EditResult
    fun setStateLifetime(stateId: String, lifetime: StateLifetime, resetValue: String? = null): EditResult
    fun addStateValue(stateId: String, value: String): EditResult
    /** Append a sparse variant, refusing invalid/conflicting payloads without rewriting an existing row. */
    fun addStateVariant(buttonId: String, variant: StateVariant): EditResult
    /**
     * Change an existing conjunction without replacing its payload or authored position. Conditions alone must identify
     * exactly one row; a row index plus its expected snapshot can select one of several matching rows safely.
     */
    fun setVariantConditions(buttonId: String, conditions: List<StateCondition>, newConditions: List<StateCondition>,
                             variantIndex: Int? = null, expectedVariant: StateVariant? = null): EditResult
    /** Words/media/description while [conditions] hold; nulls inherit the base, the existing symbol is kept. Creates the variant if needed. */
    fun setVariantPresentation(buttonId: String, conditions: List<StateCondition>, text: String?, iconAssetId: String?, imageAssetId: String?, description: String?,
                               variantIndex: Int? = null, expectedVariant: StateVariant? = null): EditResult
    /** Symbol shown in this variant instead of its words, or null to show its words again. */
    fun setVariantSymbol(buttonId: String, conditions: List<StateCondition>, symbol: String?,
                         variantIndex: Int? = null, expectedVariant: StateVariant? = null): EditResult
    /** What [trigger] does while all [conditions] hold; null inherits the base action again. */
    fun setVariantBinding(buttonId: String, conditions: List<StateCondition>, trigger: Trigger, effect: Effect?,
                          variantIndex: Int? = null, expectedVariant: StateVariant? = null, stepDistanceDp: Float? = null): EditResult
    fun setVariantStyleOverride(buttonId: String, conditions: List<StateCondition>, override: StyleProperties?,
                                variantIndex: Int? = null, expectedVariant: StateVariant? = null): EditResult
    fun removeStateVariant(buttonId: String, conditions: List<StateCondition>,
                           variantIndex: Int? = null, expectedVariant: StateVariant? = null): EditResult

    /** Keyboards of the draft that use [ref], through their dependency closure: "Used by N keyboards". */
    fun keyboardsUsing(ref: ObjectRef): List<String>

    /** The same for every object at once (one closure per keyboard), for screens that show many usage labels. */
    fun keyboardUsage(): Map<ObjectRef, List<String>>

    /** Hold-to-repeat on or off; "on" repeats the key's tap action. */
    fun setRepeat(buttonId: String, enabled: Boolean): EditResult

    /** Per-key repeat speed; nulls inherit from the group/keyboard/defaults again. */
    fun setRepeatTiming(buttonId: String, initialDelayMs: Long?, intervalMs: Long?): EditResult

    /** Gives one placement its own copy of its button; [EditResult.Applied.createdId] names the copy. */
    fun detachCopy(groupId: String, row: Int, column: Int): EditResult

    /** D78: isolate one occurrence and its shared ancestors in one draft/history transaction. */
    fun isolateKeyForKeyboard(keyboardId: String, groupId: String, row: Int, column: Int): EditResult

    /**
     * Replaces the draft with the configuration that is activated now (its stored source), so editing can restart from
     * what is in use. Null when nothing can be recovered. A failed replacement write returns a draft problem.
     */
    fun draftFromActive(): DraftState?

    /** Replaces the draft with the built-in keyboards. The active configuration is unchanged. */
    fun resetDraft(): DraftState

    /**
     * Undo and redo of draft changes (D46): every change an author made (edits, JSON saves, imports, resets) can be
     * undone, most recent first; a new change clears redo. In memory, bounded; not kept across app restarts.
     * Authoring undo only: it has nothing to do with the UNDO/REDO key actions ([dev.mollikey.core.model.EditorActionKind]),
     * which ask the host app's text editor to undo typing and share no code or state with this.
     */
    fun undo(): EditResult
    fun redo(): EditResult
    fun canUndo(): Boolean
    fun canRedo(): Boolean
    /** Name the next change, for "Undo: ..." (D46); a change nobody named is "the last change". */
    fun nameNextChange(label: String)
    /** What undo would undo, and what redo would redo, in the names they were given. */
    fun undoLabel(): String?
    fun redoLabel(): String?

    /** The keyboards, groups and keys the built-in keyboards consist of: examples, listed after the author's own (D43). */
    fun builtInObjects(): Set<dev.mollikey.core.model.ObjectRef>

    /** Validate → compile → write generation → atomic switch. Invalid or unreadable drafts never activate. */
    fun activate(): ActivateResult

    /** Publish a usable visual snapshot if it is still current and needs activation. Null means no write was made. */
    fun activateIfCurrent(draft: DraftState): ActivateResult?

    /** Save an edited JSON submission and publish that exact text under the same writer lock. */
    fun activateJson(source: String, edited: Boolean): JsonActivation

    // --- Events -------------------------------------------------------------------------------------------------

    /** Called (on the activating thread) after every successful activation. */
    fun observeActive(listener: (ActiveConfiguration) -> Unit): Subscription
    /** Successful draft writes, including undo/redo and JSON edits. Listeners must not throw or do blocking work. */
    fun observeDraft(listener: () -> Unit): Subscription
    /** Payloads reachable from draft, history and retained activations. Null means unreadable state: do not prune. */
    fun retainedPackPayloads(): Set<dev.mollikey.core.model.PackPayloadRef>?
    /** Usable draft packs, or the verified active/recovery generation's packs while the draft is unfinished. */
    fun dictionaryPacks(): List<dev.mollikey.core.model.InstalledPack>

    companion object {
        /** Largest configuration text accepted anywhere, including imports (SEC-003). */
        const val MAX_CONFIG_BYTES = dev.mollikey.core.model.Codec.MAX_JSON_BYTES
    }
}

data class ActiveConfiguration(
    val bundle: CompiledBundle,
    val generation: Int?,
    val source: Source,
    val activePointerUnreadable: Boolean = false,
) {
    enum class Source { ACTIVE, FALLBACK, BUILT_IN }
}

/** A decoded draft. [bundle] is null when the draft has errors; [message] is set when it cannot be read at all. */
data class DraftState(
    val workspace: Workspace?, val bundle: CompiledBundle?, val report: ValidationReport?, val message: String? = null,
    /** What loading upgraded from an older version (D42), to tell the author once. */
    val notes: List<String> = emptyList(),
    /** Identity of the exact saved text from which this state was produced. */
    val sourceDigest: String? = null,
) {
    val readable get() = workspace != null
}

enum class DraftPublication { SUPERSEDED, REPAIR, SAVE_REQUIRED, READY, ON }

data class JsonActivation(val result: ActivateResult, val saved: Boolean)

sealed class CheckResult {
    data class Checked(val report: ValidationReport) : CheckResult()
    /** An unreadable JSON draft may still have been saved for later repair. */
    data class Unreadable(val message: String, val persisted: Boolean = false) : CheckResult()
    data object SaveFailed : CheckResult()
}

/** A compiled preview of one group: show [keyboardId] of [bundle]. */
data class GroupPreview(val bundle: CompiledBundle, val keyboardId: String)

sealed class ExportResult {
    data class Exported(val json: String, val keyboardId: String, val notes: List<String>) : ExportResult()
    data class Unavailable(val message: String) : ExportResult()
}

sealed class ArchiveExport {
    data class Exported(val bytes: ByteArray, val keyboardId: String, val notes: List<String>) : ArchiveExport()
    data class Unavailable(val message: String) : ArchiveExport()
}

/** D55: the outcome of installing a pack. [words]: its word lists by language, for the app's word store. */
sealed class PackResult {
    data class Installed(val pack: dev.mollikey.core.model.InstalledPack, val words: Map<String, String>, val notes: List<String>, val state: DraftState,
                         /** D60: its input method dictionaries, by kind, for the platform to keep with the word lists. */
                         val lexicons: Map<String, String> = emptyMap()) : PackResult()
    data class Rejected(val problems: List<String>, val report: ValidationReport? = null) : PackResult()
    data class Unavailable(val message: String) : PackResult()
}

sealed class ImportResult {
    data class Imported(val keyboardId: String, val renamed: Int, val reused: Int, val added: Int, val state: DraftState) : ImportResult()
    /** The package itself is unusable (format, integrity), or the merged configuration does not validate. */
    data class Rejected(val problems: List<String>, val report: ValidationReport? = null) : ImportResult()
    data class Unavailable(val message: String) : ImportResult()
}

/** Location after isolating or arranging a key; context may be a language variant over its editable group. */
data class CreatedPlacement(val groupId: String, val row: Int, val column: Int, val contextGroupId: String)

sealed class EditResult {
    data class Applied(val state: DraftState, val createdId: String? = null, val createdPlacement: CreatedPlacement? = null) : EditResult()
    data class Rejected(val report: ValidationReport) : EditResult()
    /** Not possible as asked, with a reason for the author (for example a refused keyboard edit). */
    data class Unavailable(val message: String) : EditResult()
}

sealed class ActivateResult {
    data class Activated(val generation: Int, val report: ValidationReport) : ActivateResult()
    data class Invalid(val report: ValidationReport) : ActivateResult()
    data class Unreadable(val message: String) : ActivateResult()
    /** The previous generation stays active. Storage failures identify which operation failed. */
    data class Failed(val message: String, val storage: StorageFailure? = null) : ActivateResult()

    enum class StorageFailure { SAVE_DRAFT, PUBLISH }
}

fun interface Subscription { fun cancel() }
