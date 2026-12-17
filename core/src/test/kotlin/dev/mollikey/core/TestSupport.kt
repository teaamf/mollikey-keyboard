package dev.mollikey.core

import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.CompiledBundle
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.model.*
import dev.mollikey.core.runtime.EditorPort
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.runtime.PlatformPort
import dev.mollikey.core.templates.Templates

/**
 * Independent outcome oracle for JVM tests: a model of an editor's text, cursor and composing region.
 * Assertions read [visible], never the session's own state.
 */
class FakeEditor(override val isMultiLine: Boolean = false, override val isSensitive: Boolean = false, var hasAction: Boolean = false) : EditorPort {
    val committed = StringBuilder()
    /** D67: the field asks for capitals at sentence start. */
    var sentenceCaps = false
    override val wantsSentenceCaps get() = sentenceCaps
    var composing = ""
    var selection: IntRange? = null
    val actions = mutableListOf<EditorActionKind>()

    val visible get() = committed.toString() + composing

    override fun commitText(text: String): Boolean { composing = ""; committed.append(text); return true }
    var composingCalls = 0
    override fun setComposingText(text: String) { composingCalls++; composing = text }
    override fun finishComposingText() { committed.append(composing); composing = "" }
    /** How often the session asked for the text before the cursor (on a phone, each ask crosses processes). */
    var beforeReads = 0
    override fun textBeforeCursor(maxChars: Int) = committed.takeLast(maxChars).toString().also { beforeReads++ }
    override fun hasSelection() = selection != null
    override fun deleteSelection() { selection?.let { committed.delete(it.first, it.last + 1) }; selection = null }
    override fun deleteBefore(utf16Units: Int) { committed.setLength(maxOf(0, committed.length - utf16Units)) }
    override fun performAction(action: EditorActionKind): Boolean { actions += action; return hasAction }
    val moves = mutableListOf<CursorDirection>()
    override fun moveCursor(direction: CursorDirection): Boolean { moves += direction; return true }
    val extends = mutableListOf<CursorDirection>(); var selectAlls = 0
    override fun extendSelection(direction: CursorDirection): Boolean { extends += direction; return true }
    override fun selectAll(): Boolean { selectAlls++; return true }
    /** MIME types the field accepts as rich content; null means everything. */
    var acceptedMimeTypes: Set<String>? = null
    override fun acceptsContent(mimeType: String) = acceptedMimeTypes?.contains(mimeType) ?: true
}

open class FakePlatform(var audioOk: Boolean = true, var speechOk: Boolean = true, var imageOk: Boolean = false) : PlatformPort {
    val played = mutableListOf<String>(); val spoken = mutableListOf<String>(); val images = mutableListOf<String>(); val notices = mutableListOf<String>()
    val feedbacks = mutableListOf<dev.mollikey.core.resolve.FeedbackCue>()
    override fun feedback(cue: dev.mollikey.core.resolve.FeedbackCue, soundAsset: Asset?) { feedbacks += cue }
    var switched = 0
    val switchedKeyboards = mutableListOf<String>()
    var switchKeyboardOk = true
    override fun playAudio(asset: Asset) = audioOk.also { if (it) played += asset.id }
    val spokenLanguages = mutableListOf<String?>()
    override fun speak(text: String, languageTag: String?) = speechOk.also { if (it) { spoken += text; spokenLanguages += languageTag } }
    override fun commitImage(asset: Asset) = imageOk.also { if (it) images += asset.id }
    override fun switchToNextInputMethod(): Boolean { switched++; return true }
    override fun switchKeyboard(keyboardId: String): Boolean = switchKeyboardOk.also { if (it) switchedKeyboards += keyboardId }
    override fun notice(message: String) { notices += message }
}

object Fixtures {
    val builtIn: Workspace by lazy { Templates.workspace() }
    val bundle: CompiledBundle by lazy { (Compiler.compile(builtIn) as CompileResult.Ok).bundle }

    fun session(keyboard: String, editor: FakeEditor = FakeEditor(), platform: FakePlatform = FakePlatform()) =
        KeyboardSession(bundle, keyboard, editor, platform)

    /** A minimal valid workspace to mutate in validation tests. */
    fun minimal() = Workspace(
        keyboards = listOf(Keyboard("kb", groupIds = listOf("g"), stateIds = listOf("case"))),
        layouts = listOf(Layout("l", rows = 1, columns = 3)),
        groups = listOf(Group("g", layoutId = "l", placements = listOf(Placement("a", 0, 0), Placement("shift", 0, 1), Placement("del", 0, 2)))),
        buttons = listOf(
            Button("a", presentation = Presentation("a"), bindings = listOf(Binding(Trigger.TAP, "commit-a")),
                stateVariants = listOf(StateVariant(StateCondition("case", "upper"), presentation = Presentation("A"), bindings = listOf(Binding(Trigger.TAP, "commit-upper-a"))))),
            Button("shift", presentation = Presentation("⇧", contentDescription = "Shift"), bindings = listOf(Binding(Trigger.TAP, "set-upper"))),
            Button("del", presentation = Presentation("⌫", contentDescription = "Delete"), bindings = listOf(Binding(Trigger.TAP, "delete"))),
        ),
        effects = listOf(Effect.CommitText("commit-a", "a"), Effect.CommitText("commit-upper-a", "A"),
            Effect.SetState("set-upper", "case", "upper"), Effect.DeleteBackward("delete")),
        states = listOf(StateDef("case", listOf("lower", "upper"), "lower", StateLifetime.ONE_SHOT)),
    )
}

/** Tap a key by the text it currently shows in the active group (or popup, if open). */
fun KeyboardSession.tap(label: String, trigger: Trigger = Trigger.TAP) {
    val keys = (popupGroup?.keys.orEmpty()) + activeGroup.keys
    val key = keys.firstOrNull { face(it).presentation.text == label || face(it).presentation.contentDescription == label }
        ?: error("No key '$label' in ${state.popupGroupId ?: state.groupId}: ${keys.map { face(it).presentation.text }}")
    check(trigger(key, trigger)) { "Key '$label' has no $trigger binding" }
}

fun KeyboardSession.type(text: String) = text.forEach { tap(it.toString()) }
