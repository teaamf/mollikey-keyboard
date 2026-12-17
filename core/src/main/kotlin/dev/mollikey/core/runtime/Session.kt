package dev.mollikey.core.runtime

import dev.mollikey.core.compile.CompiledBundle
import dev.mollikey.core.compile.CompiledGroup
import dev.mollikey.core.compile.CompiledKey
import dev.mollikey.core.compile.CompiledKeyboard
import dev.mollikey.core.compile.KeyFace
import dev.mollikey.core.language.Graphemes
import dev.mollikey.core.language.InputMethodEngine
import dev.mollikey.core.model.*
import dev.mollikey.core.semantics.EffectContext
import dev.mollikey.core.semantics.EffectSemantics

/** What the runtime needs from a text editor. The Android IME implements it over InputConnection. */
interface EditorPort {
    fun commitText(text: String): Boolean
    fun setComposingText(text: String)
    fun finishComposingText()
    fun textBeforeCursor(maxChars: Int): String
    /** Metadata for the latest read; null means this port uses the complete-if-short legacy contract. */
    fun precedingReadContainsFieldStart(): Boolean? = null
    /** Whether the latest read still belongs to the same editor and collapsed selection. No text is read. */
    fun precedingReadIsCurrent(): Boolean = true
    /** D67: whether the field asks for capitals at the start of sentences. */
    val wantsSentenceCaps: Boolean get() = false
    /** Host's current answer; null means unsupported, so the existing text heuristic can be used. */
    fun sentenceCapsAtCursor(): Boolean? = null
    fun hasSelection(): Boolean
    fun deleteSelection()
    fun deleteBefore(utf16Units: Int)
    /** Perform the field's action; return false if the field has none (runtime then inserts a newline for ENTER). */
    fun performAction(action: EditorActionKind): Boolean
    /** Spoken action label when [EditorActionKind.ENTER] performs a field action (e.g. Search, Send); null if Enter/newline. */
    val enterActionLabel: String? get() = null
    val isMultiLine: Boolean
    /** Move the cursor with the editor's own directional semantics. Returns false if the editor can't. */
    fun moveCursor(direction: CursorDirection): Boolean = false
    /** Move the selection's extent in [direction], keeping its anchor. Returns false if the editor can't. */
    fun extendSelection(direction: CursorDirection): Boolean = false
    /** Select the field's whole text. Returns false if the editor can't. */
    fun selectAll(): Boolean = false
    /** Whether the field can receive content of this MIME type (rich content). Default: yes. */
    fun acceptsContent(mimeType: String): Boolean = true
    /** Group the edits of one key action so the editor reports only the final state (default: no batching). */
    fun beginBatch() {}
    fun endBatch() {}
    /** Password / no-learning fields: speech and any recording are disabled (SEC-002). */
    val isSensitive: Boolean
}

/** Platform services. Each returns false when the capability is unavailable, so the runtime can report it. */
interface PlatformPort {
    /**
     * Press feedback for audio and speech (D38). Fire-and-forget: it returns nothing, and a failure here can't change
     * any Effect's result. Haptics are played by the view, which owns the vibration.
     */
    fun feedback(cue: dev.mollikey.core.resolve.FeedbackCue, soundAsset: Asset?) {}
    fun playAudio(asset: Asset): Boolean
    /** Speak [text] in [languageTag]'s voice when the phone has one, else in the phone's language (D64). */
    fun speak(text: String, languageTag: String? = null): Boolean
    fun commitImage(asset: Asset): Boolean
    /** Send a picture or recording into the app, if its field accepts that type (D44). Pictures by default. */
    fun commitMedia(asset: Asset): Boolean = if (asset.type == dev.mollikey.core.model.AssetType.AUDIO) false else commitImage(asset)
    fun switchToNextInputMethod(): Boolean
    fun switchKeyboard(keyboardId: String): Boolean = false
    /** Hand over to the phone's voice-typing keyboard (D50); false if there is none. MolliKey never listens. */
    fun switchToVoiceInput(): Boolean = false
    /** Whether the phone has a voice-typing keyboard turned on. */
    val voiceInputAvailable: Boolean get() = false
    /** Open the MolliKey app (D50). */
    fun openMolliKey(): Boolean = false
    /** Show the bar's tools panel (D54). */
    fun showTools(): Boolean = false
    fun notice(message: String)
}

/** Everything the runtime keeps while a keyboard is in use (RUN-002). Never persisted into configuration. */
data class RuntimeState(
    val keyboardId: String,
    val groupId: String,
    val popupGroupId: String? = null,
    val popupAnchor: String? = null,
    val values: Map<String, String>,
    val languageProfileId: String?,
    /** Index of the highlighted candidate; back to 0 whenever the composition or its candidates change. */
    val candidateHighlight: Int = 0,
)

/**
 * Executes Effects against an editor (SPEC §8). Generic: no branch depends on ids or labels (CORE-001).
 * Not thread-safe: the IME calls it from the main thread only.
 */
class KeyboardSession(
    val bundle: CompiledBundle,
    keyboardId: String?,
    private val editor: EditorPort,
    private val platform: PlatformPort,
) {
    var keyboard: CompiledKeyboard = bundle.keyboard(keyboardId); private set
    var state: RuntimeState = initialState(); private set
    /** Whether [engine] was made for a sensitive field (declared first: [engine]'s initialiser sets it). */
    private var engineForSensitive = false
    private var fieldWantedSentenceCaps = editor.wantsSentenceCaps
    var engine: InputMethodEngine = engineFor(state.languageProfileId); private set
    /** Composing text currently shown in the editor, so unchanged compositions cost no editor calls. */
    private var shownComposing = ""
    /** G10: 0 = idle, 1 = non-whitespace text committed, 2 = single space followed it (never text stored). */
    private var doubleSpaceStage = 0
    private val hasComposition get() = engine.composing.isNotEmpty() || engine.candidates.isNotEmpty()
    private val listeners = mutableListOf<() -> Unit>()

    fun onChange(l: () -> Unit) { listeners += l }
    private fun changed() = listeners.forEach { it() }

    private fun initialState() = RuntimeState(
        keyboardId = keyboard.id,
        groupId = keyboard.initialGroupId,
        values = keyboard.stateIds.mapNotNull { id -> bundle.states[id]?.let { id to it.initial } }.toMap(),
        languageProfileId = keyboard.languageProfileId,
    )

    /**
     * A password (sensitive) field always types directly: no composition and no candidates are ever made from what
     * is typed there, whatever the keyboard's input method (D63; Android's IME guidance on password fields).
     */
    private fun engineFor(lpId: String?): InputMethodEngine {
        engineForSensitive = editor.isSensitive
        if (engineForSensitive) return InputMethodEngine.create(InputMethodKind.DIRECT)
        val p = lpId?.let { bundle.languageProfiles[it] }
        return InputMethodEngine.create(p?.inputMethod ?: InputMethodKind.DIRECT, rules = p?.rules.orEmpty())
    }

    /**
     * The same field restarted (its type may have changed, e.g. "show password"): if it became, or stopped being,
     * sensitive, drop any composition and switch engines. Reconcile automatic capitals when its request changes too.
     */
    fun fieldRestarted() {
        val sensitivityChanged = editor.isSensitive != engineForSensitive
        if (!sensitivityChanged && editor.wantsSentenceCaps == fieldWantedSentenceCaps) return
        fieldWantedSentenceCaps = editor.wantsSentenceCaps
        if (sensitivityChanged) {
            engine.reset(); editor.finishComposingText(); shownComposing = ""; doubleSpaceStage = 0
            lastBehaviour = null; lastChange = null
            engine = engineFor(state.languageProfileId)
        }
        runBehaviours()
        if (sensitivityChanged && editor.isSensitive) {
            setByBox.clear(); recoverableChanges.clear(); lastBehaviour = null
        }
        changed()
    }

    /** RUN-003: a new editor session starts from configured initial values. */
    fun resetForNewField() {
        engine.reset(); shownComposing = ""; doubleSpaceStage = 0; setByBox.clear(); recoverableChanges.clear(); lastBehaviour = null; state = initialState(); engine = engineFor(state.languageProfileId)
        fieldWantedSentenceCaps = editor.wantsSentenceCaps; lastChange = null; runBehaviours(); changed()
    }

    /** The host moved the cursor away from the composition: drop it without committing. */
    fun abandonComposition() {
        doubleSpaceStage = 0
        if (engine.composing.isEmpty() && shownComposing.isEmpty()) return
        engine.reset(); editor.finishComposingText(); shownComposing = ""; changed()
    }

    val activeGroup: CompiledGroup get() = keyboard.groups.getValue(state.groupId)
    /** Whether the field being typed in is sensitive (a password): nothing typed there may be shown or spoken. */
    val inSensitiveField: Boolean get() = editor.isSensitive
    /** The language of what is typed now (the active language profile's), for speech (D64). */
    val languageTag: String? get() = state.languageProfileId?.let { bundle.languageProfiles[it] }?.language
    val popupGroup: CompiledGroup? get() = state.popupGroupId?.let { keyboard.groups[it] }
    fun face(key: CompiledKey): KeyFace = key.face(state.values)

    /** Spoken accessible name for [key]: contextual Enter action label when TAP runs the field's action, else presentation's label. */
    fun spokenLabel(key: CompiledKey): String? {
        val current = face(key)
        val tapEffect = current.bindings[Trigger.TAP]?.let { bundle.effects[it] }
        if (tapEffect is Effect.EditorAction && tapEffect.action == EditorActionKind.ENTER) {
            editor.enterActionLabel?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return current.presentation.spokenLabel
    }
    val textDirection: TextDirection
        get() = state.languageProfileId?.let { bundle.languageProfiles[it] }?.writingSystemIds?.firstOrNull()
            ?.let { bundle.writingSystems[it]?.textDirection } ?: TextDirection.AUTO

    /** The highlighted candidate, or null when there are no candidates. */
    val highlightedCandidate: Int?
        get() = engine.candidates.let { c -> if (c.isEmpty()) null else state.candidateHighlight.coerceIn(0, c.size - 1) }

    /**
     * Runtime presentation state of a key (STYLE-006), at two levels. All are semantic facts from [EffectSemantics],
     * never visual choices; a theme only decides how they look.
     * - [availableTriggers] (binding level): the triggers whose action can run now. Only these fire, and only these are
     *   offered to accessibility services.
     * - [disabled] (placement level): the key has bindings but none can run. A key whose tap is unavailable but whose
     *   long-press works is enabled, with only LONG_PRESS available.
     * - [selected]: its TAP action is a choice that is already current.
     */
    data class KeyStatus(val selected: Boolean, val disabled: Boolean, val availableTriggers: Set<Trigger> = emptySet())

    fun status(key: CompiledKey): KeyStatus {
        val bindings = face(key).bindings
        if (bindings.isEmpty()) return KeyStatus(selected = false, disabled = false)
        val tap = bindings[Trigger.TAP]?.let { bundle.effects[it] }
        val available = bindings.keys.filterTo(sortedSetOf()) { isAvailable(key, it) }
        return KeyStatus(
            selected = tap != null && EffectSemantics.current(tap, context),
            disabled = available.isEmpty(),
            availableTriggers = available,
        )
    }

    /** What [trigger] on [key] does, in plain language: the label of its accessibility action. */
    fun describe(key: CompiledKey, trigger: Trigger): String? =
        face(key).bindings[trigger]?.let { bundle.effects[it] }?.let {
            EffectSemantics.describe(it, { g -> g }, { id -> bundle.keyboards.firstOrNull { k -> k.id == id }?.name ?: id })
        }

    /** Whether [trigger] on [key] is bound to an action that can run now. */
    fun isAvailable(key: CompiledKey, trigger: Trigger): Boolean =
        face(key).bindings[trigger]?.let { bundle.effects[it] }?.let(::isAvailable) ?: false

    fun isAvailable(e: Effect): Boolean = EffectSemantics.available(e, context)
    fun isCurrent(e: Effect): Boolean = EffectSemantics.current(e, context)

    /** The read-only view of this session that Effect semantics decide from. */
    private val context = object : EffectContext {
        override val groupIds get() = keyboard.groups.keys
        override val keyboardIds get() = bundle.keyboards.map { it.id }.toSet()
        override val languageProfileIds get() = bundle.languageProfiles.keys
        override val payloadIds get() = bundle.payloads.keys
        override fun asset(id: String) = bundle.assets[id]
        override val stateValues get() = state.values
        override val groupId get() = state.groupId
        override val keyboardId get() = keyboard.id
        override val languageProfileId get() = state.languageProfileId
        override val candidateCount get() = engine.candidates.size
        override val highlightedCandidate get() = this@KeyboardSession.highlightedCandidate
        override val editorIsMultiLine get() = editor.isMultiLine
        override fun editorAccepts(mimeType: String) = editor.acceptsContent(mimeType)
        override val voiceInputAvailable get() = platform.voiceInputAvailable
        override val editorIsSensitive get() = editor.isSensitive
    }

    /**
     * Press feedback for [key] (D38): on the press of an enabled key, before any Effect runs. A key none of whose
     * actions can run gets none (null). Platform failures are contained here, so feedback can never alter an Effect's
     * result or whether a one-shot state is consumed; the Effect, in turn, never consults this.
     */
    fun pressFeedback(key: CompiledKey): dev.mollikey.core.resolve.FeedbackCue? {
        if (status(key).disabled) return null
        val cue = key.feedback.cue(face(key).presentation).copy(languageTag = languageTag)
        try { platform.feedback(cue, cue.soundAssetId?.let { bundle.assets[it] }) } catch (e: Exception) { /* feedback is secondary: never let it escape */ }
        return cue
    }

    /** Handle a recognized trigger on a key. Returns false if the key has no binding for it or its action is unavailable. */
    fun trigger(key: CompiledKey, trigger: Trigger): Boolean = trigger(key, trigger, keepPopup = false)

    /** The touch caller keeps the source popup in place during a stepped drag and closes it when the touch ends. */
    fun triggerDragStep(key: CompiledKey, trigger: Trigger): Boolean =
        trigger.stepDirection != null && trigger(key, trigger, keepPopup = true)

    private fun trigger(key: CompiledKey, trigger: Trigger, keepPopup: Boolean): Boolean {
        val effectId = face(key).bindings[trigger] ?: return false
        val effect = bundle.effects[effectId] ?: return false
        if (!isAvailable(effect)) {
            // Refused, never silent: say why the key did nothing.
            platform.notice(EffectSemantics.unavailableNotice(effect))
            return false
        }
        val fromPopup = state.popupGroupId != null && popupGroup?.keys?.contains(key) == true
        val compositionBefore = engine.composing to engine.candidates
        val ok = batched { execute(effect, key.buttonId) }
        // A new composition or candidate list starts from the first candidate.
        if ((engine.composing to engine.candidates) != compositionBefore) state = state.copy(candidateHighlight = 0)
        if (fromPopup && !keepPopup && effect !is Effect.ShowPopup) state = state.copy(popupGroupId = null, popupAnchor = null)
        if (ok) afterEffect(effect)
        changed()
        return true
    }

    /**
     * D72: what the last action left for the bar: a change that can be undone (delete, cut, paste, redo) or an undo.
     * Typing clears it (Undo would otherwise sit in the bar all the time). Never any text.
     */
    var lastChange: dev.mollikey.core.model.BarMoment? = null
        private set

    private fun noteChange(e: Effect) {
        lastChange = when (e) {
            is Effect.DeleteBackward -> dev.mollikey.core.model.BarMoment.AFTER_CHANGE
            is Effect.EditorAction -> when (e.action) {
                EditorActionKind.CUT, EditorActionKind.PASTE, EditorActionKind.REDO -> dev.mollikey.core.model.BarMoment.AFTER_CHANGE
                EditorActionKind.UNDO -> dev.mollikey.core.model.BarMoment.AFTER_UNDO
                else -> lastChange
            }
            else -> if (EffectSemantics.of(e).sideEffect == dev.mollikey.core.semantics.SideEffectClass.TEXT) null else lastChange
        }
    }

    /**
     * D72: the moments that hold now, from what the host reports ([fieldEmpty], [textSelected], [justCopied]: flags,
     * never text) and the last action. In a sensitive field nothing copied is offered.
     */
    fun barMoments(fieldEmpty: Boolean, textSelected: Boolean, justCopied: Boolean): Set<dev.mollikey.core.model.BarMoment> = buildSet {
        if (fieldEmpty) add(dev.mollikey.core.model.BarMoment.EMPTY_FIELD)
        if (textSelected) add(dev.mollikey.core.model.BarMoment.TEXT_SELECTED)
        if (justCopied && !editor.isSensitive) add(dev.mollikey.core.model.BarMoment.JUST_COPIED)
        lastChange?.let { add(it) }
    }

    /**
     * D72: run a bar tool from More directly (its key may not be in this keyboard's bar): the same availability rule,
     * refusal notice and bookkeeping as a key press.
     */
    fun runTool(effect: Effect): Boolean {
        if (!isAvailable(effect)) { platform.notice(EffectSemantics.unavailableNotice(effect)); return false }
        val ok = batched { execute(effect, "") }
        if (ok) afterEffect(effect)
        changed()
        return ok
    }

    /** Keys and More are two entry points for the same accepted effect. */
    private fun afterEffect(effect: Effect) {
        val semantics = EffectSemantics.of(effect)
        if (semantics.consumesOneShot) resetOneShots()
        noteChange(effect)
        when (semantics.sideEffect) {
            dev.mollikey.core.semantics.SideEffectClass.TEXT -> runBehaviours()
            dev.mollikey.core.semantics.SideEffectClass.STATE -> personTookControl()
            else -> Unit
        }
    }

    /** A tap on the candidate bar: the same behaviour as a SelectCandidate Effect. */
    fun selectCandidate(index: Int) {
        if (index !in engine.candidates.indices) return
        val accepted = batched {
            val text = chooseCandidate(index) ?: return@batched false
            if (text.isNotEmpty()) { resetOneShots(); runBehaviours() }
            true
        }
        if (!accepted) return
        state = state.copy(candidateHighlight = 0)
        changed()
    }

    private fun chooseCandidate(index: Int): String? {
        if (index !in engine.candidates.indices) return null
        return applyComposition(commitEmpty = shownComposing.isNotEmpty()) { engine.select(index) }
    }

    private inline fun <T> batched(block: () -> T): T {
        editor.beginBatch()
        try { return block() } finally { editor.endBatch() }
    }

    /** Show any compiled group of this keyboard (authoring preview); unknown ids are ignored. */
    fun showGroup(groupId: String) {
        if (groupId in keyboard.groups) { state = state.copy(groupId = groupId, popupGroupId = null, popupAnchor = null); changed() }
    }

    fun closePopup() { if (state.popupGroupId != null) { state = state.copy(popupGroupId = null, popupAnchor = null); changed() } }

    private fun execute(e: Effect, sourceButton: String): Boolean = when (e) {
        is Effect.CommitText -> commitSpaceOrLiteral(e.text)
        // Succeeds only if what the engine produced reached the editor (or it produced nothing to commit): a refused
        // commit must not consume a one-shot state (D11).
        is Effect.SendInputToken -> (applyComposition { engine.token(e.token) } != null).also { ok ->
            if (ok && e.token.isNotEmpty() && !e.token.last().isWhitespace()) doubleSpaceStage = 1 else if (ok) doubleSpaceStage = 0
        }
        is Effect.DeleteBackward -> { doubleSpaceStage = 0; deleteBackward() }
        is Effect.EditorAction -> {
            doubleSpaceStage = 0
            if (e.action == EditorActionKind.SEND) {
                if (hasComposition) {
                    platform.notice("Finish the current word before sending")
                    false
                } else {
                    editor.performAction(e.action).also { ok ->
                        if (!ok) platform.notice("This field doesn't offer Send to the keyboard")
                    }
                }
            } else if (e.action.isHostCommand) {
                // The host owns history, selection and clipboard. Its answer is reported as-is: a refusal is shown, never
                // claimed as success.
                flushComposition() && editor.performAction(e.action).also { ok ->
                    if (!ok) platform.notice("This app doesn't support ${e.action.name.lowercase()} from the keyboard")
                }
            } else {
                if (hasComposition) flushComposition()
                else if (!editor.performAction(e.action) && e.action == EditorActionKind.ENTER) { commit("\n") }
                else true
            }
        }
        is Effect.SetState -> setValue(e.stateId, e.value)
        is Effect.SetStateAndReset -> setValueAndReset(e)
        is Effect.ToggleState -> {
            val def = bundle.states[e.stateId]
            if (def == null) false else {
                val cur = state.values[e.stateId] ?: def.initial
                setValue(e.stateId, def.values[(def.values.indexOf(cur) + 1) % def.values.size])
            }
        }
        is Effect.Navigate -> if (e.groupId in keyboard.groups) { state = state.copy(groupId = e.groupId, popupGroupId = null, popupAnchor = null); true } else false
        is Effect.NavigateHome -> { state = state.copy(groupId = keyboard.initialGroupId, popupGroupId = null, popupAnchor = null); true }
        is Effect.ShowPopup -> if (e.groupId in keyboard.groups) { state = state.copy(popupGroupId = e.groupId, popupAnchor = sourceButton); true } else false
        is Effect.SetInputMethod -> {
            if (e.languageProfileId !in bundle.languageProfiles || !flushComposition()) false else {
                state = state.copy(languageProfileId = e.languageProfileId); engine = engineFor(e.languageProfileId); true
            }
        }
        is Effect.SetKeyboard -> {
            val target = bundle.keyboards.firstOrNull { it.id == e.keyboardId } ?: return false
            if (!flushComposition()) return false
            if (target.id == keyboard.id) {
                platform.switchKeyboard(target.id)
                true
            } else if (!platform.switchKeyboard(target.id)) {
                false
            } else {
                keyboard = target
                shownComposing = ""
                doubleSpaceStage = 0
                setByBox.clear()
                recoverableChanges.clear()
                lastBehaviour = null
                lastChange = null
                state = initialState()
                engine = engineFor(state.languageProfileId)
                runBehaviours()
                true
            }
        }
        is Effect.DeliverAsset -> deliverAsset(e.assetId)
        is Effect.DeliverCommunicationPayload -> deliverPayload(e.payloadId)
        is Effect.SwitchInputMethod -> flushComposition() && platform.switchToNextInputMethod()
        is Effect.MoveCursor -> { doubleSpaceStage = 0; flushComposition() && editor.moveCursor(e.direction) }
        is Effect.ExtendSelection -> { doubleSpaceStage = 0; flushComposition() && editor.extendSelection(e.direction) }
        is Effect.SelectAll -> { doubleSpaceStage = 0; flushComposition() && editor.selectAll() }
        is Effect.VoiceInput -> flushComposition() && platform.switchToVoiceInput()
        is Effect.OpenMolliKey -> flushComposition() && platform.openMolliKey()
        is Effect.ShowTools -> flushComposition() && platform.showTools()
        is Effect.SelectCandidate -> !chooseCandidate(e.index).isNullOrEmpty()
        is Effect.SelectHighlightedCandidate -> !highlightedCandidate?.let(::chooseCandidate).isNullOrEmpty()
        is Effect.CandidateNext -> moveHighlight(+1)
        is Effect.CandidatePrevious -> moveHighlight(-1)
    }

    private fun moveHighlight(by: Int): Boolean {
        val h = highlightedCandidate ?: return false
        val next = (h + by).coerceIn(0, engine.candidates.size - 1)
        state = state.copy(candidateHighlight = next); return next != h
    }

    /** An accepted commit replaces the composing region. A refusal leaves our record of it intact. */
    private fun commit(text: String): Boolean = editor.commitText(text).also { if (it) shownComposing = "" }

    private fun commitSpaceOrLiteral(text: String): Boolean {
        if (text == " " && !hasComposition && bundle.doubleSpacePeriod && !editor.isSensitive && doubleSpaceStage == 2) {
            val before = editor.textBeforeCursor(2)
            if (editor.precedingReadIsCurrent() && before.length == 2 && before[1] == ' ' &&
                !before[0].isWhitespace() && before[0] !in charArrayOf('.', '!', '?', ',', ';', ':')) {
                doubleSpaceStage = 0
                editor.deleteBefore(1)
                return commit(". ")
            }
        }
        val wasComposing = hasComposition
        return commitLiteral(text, confirmSeparator = true).also { ok ->
            doubleSpaceStage = when {
                !ok || editor.isSensitive -> 0
                text == " " && (doubleSpaceStage == 1 || wasComposing) -> 2
                text.isNotEmpty() && !text.last().isWhitespace() -> 1
                else -> 0
            }
        }
    }

    private fun commitLiteral(text: String, confirmSeparator: Boolean = false): Boolean {
        if (!hasComposition) return commit(text)
        return applyComposition(commitEmpty = true) {
            val confirmed = if (confirmSeparator) engine.confirmOnSeparator(text, highlightedCandidate ?: 0) else null
            confirmed ?: (engine.finish() + text)
        } != null
    }

    /** Keep the editor's old pre-edit and the matching engine input together when a commit fails. */
    private inline fun applyComposition(commitEmpty: Boolean = false, output: () -> String): String? {
        val hadComposition = hasComposition
        val restore = engine.checkpoint()
        val text = output()
        if ((text.isNotEmpty() || commitEmpty) && !commit(text)) {
            restore()
            if (hadComposition) platform.notice("Couldn't finish the current word. Try again.")
            return null
        }
        syncComposing()
        return text
    }

    private fun setValue(stateId: String, value: String): Boolean {
        val def = bundle.states[stateId] ?: return false
        if (value !in def.values) return false
        state = state.copy(values = state.values + (stateId to value)); return true
    }

    private fun setValueAndReset(effect: Effect.SetStateAndReset): Boolean {
        val target = bundle.states[effect.stateId] ?: return false
        val reset = bundle.states[effect.resetStateId] ?: return false
        val resetValue = reset.resetValue ?: reset.initial
        if (target.id == reset.id || effect.value !in target.values || resetValue !in reset.values) return false
        state = state.copy(values = state.values + mapOf(target.id to effect.value, reset.id to resetValue))
        return true
    }

    /**
     * D81 behaviour boxes, settled once for this bundle: a box whose setting is off is not in the list at all, so it
     * costs nothing per key press. Run after text was typed or deleted or a field started, never right after the person
     * set a state themselves.
     */
    val behaviours: List<Behaviour> = listOfNotNull(SentenceCapitals.takeIf { bundle.autoCapitalize })
    /** Which box set which state, so its change can go back, and an override is counted against the right box. */
    private data class AutomaticState(val box: Behaviour, val value: String, val previous: String)
    private val setByBox = mutableMapOf<String, AutomaticState>()
    private val recoverableChanges = mutableMapOf<String, BehaviourRecovery>()
    private val counts = mutableMapOf<String, BehaviourCount>()
    /** The trace: the name of the box that acted last in this field, if any. */
    var lastBehaviour: String? = null
        private set
    /** How often each box acted and how often the person overrode it straight away (in memory; never text). */
    fun behaviourCounts(): Map<String, BehaviourCount> = counts.toMap()

    fun behaviourStatus(): List<BehaviourStatus> = behaviours.map { box ->
        BehaviourStatus(box.id, box.name, counts[box.id] ?: BehaviourCount(),
            recoverableChanges[box.id]?.takeUnless { editor.isSensitive })
    }

    /** Reverse only states still owned by this exact decision. No field reads, text edits or host Undo. */
    fun undoBehaviour(recovery: BehaviourRecovery): Boolean {
        if (editor.isSensitive || recoverableChanges[recovery.id] !== recovery) return false
        val owned = setByBox.filterValues { it.box.id == recovery.id }
        if (owned.isEmpty() || owned.any { (id, set) -> state.values[id] != set.value }) return false
        state = state.copy(values = state.values + owned.mapValues { it.value.previous })
        owned.keys.forEach { setByBox.remove(it) }
        recoverableChanges.remove(recovery.id)
        counts[recovery.id] = (counts[recovery.id] ?: BehaviourCount()).let { it.copy(overridden = it.overridden + 1) }
        changed()
        return true
    }

    private fun runBehaviours(reconciling: Boolean = false) {
        val previousOwned = if (reconciling) setByBox.mapValues { it.value.box.id to it.value.value } else emptyMap()
        // What a box set earlier goes back once the moment no longer calls for it.
        var v0 = state.values
        for ((id, set) in setByBox) {
            if (v0[id] == set.value) v0 = v0 + (id to set.previous)
        }
        setByBox.clear(); recoverableChanges.clear(); state = state.copy(values = v0)
        if (behaviours.isEmpty()) return
        // One reading of the field for every box.
        val moment = Moment({ editor.textBeforeCursor(Moment.CHARS) }, editor.wantsSentenceCaps, editor.isSensitive, engine.composing.isNotEmpty(),
            state.values, keyboard.stateIds, bundle.states, { editor.sentenceCapsAtCursor() })
        var v = state.values
        for (b in behaviours) {
            val wants = b.decide(moment).filter { (id, value) -> id !in setByBox && v[id] != value } // Earlier boxes keep ownership; no-ops are not actions.
            if (wants.isEmpty()) continue
            wants.forEach { (id, value) -> setByBox[id] = AutomaticState(b, value, v[id] ?: bundle.states.getValue(id).initial) }
            v = v + wants
            recoverableChanges[b.id] = BehaviourRecovery(b.id, b.name)
            if (!reconciling || wants.any { (id, value) -> previousOwned[id] != (b.id to value) }) {
                counts[b.id] = (counts[b.id] ?: BehaviourCount()).let { it.copy(acted = it.acted + 1) }
            }
            lastBehaviour = b.name
        }
        state = state.copy(values = v)
    }

    /** Reconcile automatic behaviours after host selection/cursor settles asynchronously; never double-counts identical actions. */
    fun reconcileBehaviours() {
        if (behaviours.isEmpty()) return
        val before = state
        runBehaviours(reconciling = true)
        if (state != before) changed()
    }

    /** The person set a state themselves: what a box set there counts as overridden, and the person wins. */
    private fun personTookControl() {
        val overridden = setByBox.filter { (id, set) -> state.values[id] != set.value }.values.map { it.box.id }.toSet()
        for (id in overridden) {
            counts[id] = (counts[id] ?: BehaviourCount()).let { it.copy(overridden = it.overridden + 1) }
        }
        setByBox.clear(); recoverableChanges.clear()
    }

    /** D11: ONE_SHOT states return to their reset value after content is produced. */
    private fun resetOneShots() {
        var v = state.values
        for ((id, cur) in state.values) {
            val def = bundle.states[id] ?: continue
            if (def.lifetime == StateLifetime.ONE_SHOT) {
                val reset = def.resetValue ?: def.initial
                if (cur != reset) v = v + (id to reset)
            }
        }
        state = state.copy(values = v)
    }

    private fun flushComposition(): Boolean = !hasComposition ||
        applyComposition(commitEmpty = shownComposing.isNotEmpty()) { engine.finish() } != null

    private fun syncComposing() {
        val c = engine.composing
        if (c == shownComposing) return
        editor.setComposingText(c)
        if (c.isEmpty()) editor.finishComposingText()
        shownComposing = c
    }

    private fun deleteBackward(): Boolean {
        if (engine.backspace()) { syncComposing(); return true }
        if (editor.hasSelection()) { editor.deleteSelection(); return true }
        var requested = 32
        var previous: String? = null
        while (true) {
            val before = editor.textBeforeCursor(requested)
            if (!editor.precedingReadIsCurrent() || before.length > requested || previous?.let { !before.endsWith(it) } == true) {
                platform.notice("Text changed. Try Delete again.")
                return false
            }
            val complete = editor.precedingReadContainsFieldStart() ?: (before.length < requested)
            val n = Graphemes.lastClusterLengthInWindow(before, complete)
            if (n != null) {
                if (!editor.precedingReadIsCurrent()) { platform.notice("Text changed. Try Delete again."); return false }
                if (n > 0) editor.deleteBefore(n)
                return true
            }
            if (requested == 4096 || previous?.let { before.length <= it.length } == true) {
                platform.notice("Select the character, then delete it.")
                return false
            }
            previous = before
            requested = (requested * 2).coerceAtMost(4096)
        }
    }

    private fun deliverAsset(id: String): Boolean {
        val a = bundle.assets[id] ?: return false
        val ok = when (a.type) {
            AssetType.AUDIO -> platform.playAudio(a)
            AssetType.IMAGE, AssetType.ICON -> {
                if (!flushComposition()) return false
                platform.commitImage(a)
            }
        }
        if (!ok) platform.notice("This app can't receive that content")
        return ok
    }

    /** D13/D44. Follow the authored delivery policy in order. A media refusal can trigger the author's chosen words. */
    private fun deliverPayload(id: String): Boolean {
        val p = bundle.payloads[id] ?: return false
        val policy = p.deliveryPolicyId?.let { bundle.deliveryPolicies[it] }
            ?: DeliveryPolicy("default", playAudio = true, speakText = p.audioAssetId == null, commitText = false)
        var any = false
        val failed = mutableListOf<String>()
        if (policy.playAudio && p.audioAssetId != null) {
            val a = bundle.assets[p.audioAssetId]
            if (a != null && platform.playAudio(a)) any = true else failed += "audio"
        }
        if (policy.speakText && !p.text.isNullOrEmpty()) {
            if (!editor.isSensitive && platform.speak(p.text, languageTag)) any = true else failed += "speech"
        }
        if (policy.commitText && !p.text.isNullOrEmpty()) {
            if (commitLiteral(p.text)) any = true else failed += "text"
        }
        var refused = false
        if (policy.commitImage && p.imageAssetId != null) {
            val a = bundle.assets[p.imageAssetId]
            if (a != null && platform.commitMedia(a)) any = true else { failed += "picture"; refused = true }
        }
        if (policy.commitAudio && p.audioAssetId != null) {
            val a = bundle.assets[p.audioAssetId]
            if (a != null && platform.commitMedia(a)) any = true else { failed += "recording"; refused = true }
        }
        // D44: the words the author chose for this case, typed only because the app refused the file.
        if (refused && policy.textIfMediaRefused && !p.text.isNullOrEmpty()) {
            if (commitLiteral(p.text)) { platform.notice("This app can't take the ${failed.joinToString(" or ")}; typed its words instead"); return true }
            failed += "text"
        }
        if (failed.isNotEmpty()) platform.notice("Could not deliver: ${failed.joinToString()}")
        return any
    }
}
