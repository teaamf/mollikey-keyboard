package dev.mollikey.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SettingsBackupRestore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Sync
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mollikey.app.data.EditorDrafts.Live
import dev.mollikey.app.data.Repository
import dev.mollikey.core.config.DraftState
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.edit.KeyAction
import dev.mollikey.core.edit.GroupEditing
import dev.mollikey.core.model.Button
import dev.mollikey.core.model.Trigger
import dev.mollikey.core.model.Workspace
import dev.mollikey.core.model.Kind
import dev.mollikey.core.model.ObjectRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The authoring UI's shared state (D43, D46): the draft and the last result. Every change goes through one validating
 * service command off the main thread, and reaches the keyboard on its own shortly after (no Apply step); undo and
 * redo are the safety net.
 */
internal class Authoring(val repo: Repository, private val scope: CoroutineScope) {
    val config get() = repo.config
    private val editor get() = repo.editorDrafts
    private var loaded by mutableStateOf(false)
    val draft get() = editor.view.draft.takeIf { loaded }
    var message by mutableStateOf<String?>(null)
    /** A pack read and shown before anything is installed (D55), whichever way it was opened; Install installs it. */
    var packOffer by mutableStateOf<Pair<ByteArray, dev.mollikey.core.edit.PackContents>?>(null)
    var busy by mutableStateOf(false)
    var canUndo by mutableStateOf(false)
    var canRedo by mutableStateOf(false)
    /** What Undo / Redo would change, in words (D46: they always say what they do). */
    var undoLabel by mutableStateOf<String?>(null)
    var redoLabel by mutableStateOf<String?>(null)
    /** The message describes a change Undo would reverse (never an error, a refusal or a keyboard choice). */
    var messageIsUndoable by mutableStateOf(false)
    /** The latest command was refused; its reason takes priority over the continuing publication warning. */
    var messageIsFailure by mutableStateOf(false)
        private set
    /** Bumped by undo and redo, so screens holding typed values reload them from the restored draft. */
    var historyVersion by mutableIntStateOf(0)

    /** Say something that is not an undoable change (a choice, a refusal, a hint). */
    fun say(text: String?, failure: Boolean = false) {
        message = text; messageIsUndoable = false; messageIsFailure = failure
    }
    val live get() = if (loaded) editor.view.live else Live.CHECKING
    val applyProblem get() = editor.view.problem.takeIf { loaded }

    /** The combined shipped and pack-owned object set used by existing deletion guards and shared-part lists. */
    val builtIn: BuiltIn get() {
        val d = draft
        builtInCache?.takeIf { it.first === d }?.let { return it.second }
        val refs = baseBuiltIn + (d?.workspace?.let { dev.mollikey.core.edit.Packs.owned(it) } ?: emptySet())
        fun of(k: Kind) = refs.filter { it.kind == k }.map { it.id }.toSet()
        return BuiltIn(of(Kind.KEYBOARD), of(Kind.GROUP), of(Kind.BUTTON), refs).also { builtInCache = d to it }
    }
    private val baseBuiltIn by lazy { config.builtInObjects() }
    private val shippedKeyboards by lazy { baseBuiltIn.filter { it.kind == Kind.KEYBOARD }.map { it.id }.toSet() }
    fun isBuiltInKeyboardExample(id: String) = id in shippedKeyboards && id !in readOnly.keyboards
    private var builtInCache: Pair<DraftState?, BuiltIn>? = null

    /** What can't be changed in the editor: installed packs' objects only; built-ins are editable (D57). */
    val readOnly: BuiltIn get() {
        val d = draft
        readOnlyCache?.takeIf { it.first === d }?.let { return it.second }
        val refs = d?.workspace?.let { dev.mollikey.core.edit.Packs.owned(it) } ?: emptySet()
        fun of(k: Kind) = refs.filter { it.kind == k }.map { it.id }.toSet()
        return BuiltIn(of(Kind.KEYBOARD), of(Kind.GROUP), of(Kind.BUTTON), refs).also { readOnlyCache = d to it }
    }
    private var readOnlyCache: Pair<DraftState?, BuiltIn>? = null

    /** D57: the built-ins the person has changed, each with Restore original. */
    val edited: Set<ObjectRef> get() {
        val d = draft
        editedCache?.takeIf { it.first === d }?.let { return it.second }
        return (d?.workspace?.let { dev.mollikey.core.edit.BuiltInSync.edited(it) } ?: emptySet()).also { editedCache = d to it }
    }
    private var editedCache: Pair<DraftState?, Set<ObjectRef>>? = null

    suspend fun load() {
        editor.load()
        loaded = true
        refreshHistory()
    }

    fun hideDraft() { loaded = false }

    suspend fun <T> saveDraft(command: () -> T, savedDraft: (T) -> DraftState?): T {
        val result = editor.save(command, savedDraft = savedDraft).await()
        refreshHistory()
        return result
    }

    fun recoverDraft(fromActive: Boolean, onFailure: (String?) -> Unit) {
        val recovery = editor.save({ if (fromActive) config.draftFromActive() else config.resetDraft() }, keepExact = fromActive) {
            it?.takeIf { draft -> draft.bundle != null }
        }
        scope.launch {
            val next = recovery.await()
            refreshHistory()
            if (next?.bundle != null) say("A fresh draft is ready.") else onFailure(next?.message)
        }
    }

    private suspend fun refreshHistory() {
        val (ul, rl) = withContext(Dispatchers.Default) { config.undoLabel() to config.redoLabel() }
        canUndo = ul != null; canRedo = rl != null
        undoLabel = ul; redoLabel = rl
    }

    /** Run one command; on success show [done] and hand the result to [then] (for a created object's id). */
    fun perform(done: String, then: (EditResult.Applied) -> Unit = {}, command: () -> EditResult) =
        run(done, then) { config.nameNextChange(done.trimEnd('.')); command() }

    private fun run(done: String, then: (EditResult.Applied) -> Unit, undoable: Boolean = true, command: () -> EditResult) {
        say("Saving…"); busy = true
        val saved = editor.save(command) { (it as? EditResult.Applied)?.state }
        scope.launch {
            val r = saved.await()
            busy = false
            when (r) {
                // The message comes after [then]: it may navigate, and navigating clears the last message.
                is EditResult.Applied -> {
                    then(r)
                    message = done; messageIsUndoable = undoable; messageIsFailure = false
                    refreshHistory()
                }
                is EditResult.Rejected -> say("Not changed: " + r.report.errors.joinToString("; ") { it.message }, failure = true)
                is EditResult.Unavailable -> say(r.message, failure = true)
            }
        }
    }

    /** A flow that makes several objects in one validated edit (CreationFlows); [created] is the new object's id. */
    fun create(done: String, change: (Workspace) -> Pair<Workspace, String>, then: (String) -> Unit) {
        var created: String? = null
        perform(done, then = { created?.let(then) }) { config.edit { ws -> change(ws).let { (w, id) -> created = id; w } } }
    }

    // The label is read from the service at the moment of undoing (an in-memory read): the screen's copy is refreshed
    // after each edit, so a quick tap on Undo named the change before the last one (found by the editor device test).
    fun undo() { val what = config.undoLabel(); run("Undone: ${what ?: "the last change"}.", { historyVersion++ }, undoable = false) { config.undo() }; historyVersion++ }
    fun redo() { val what = config.redoLabel(); run("Redone: ${what ?: "the last change"}.", { historyVersion++ }, undoable = false) { config.redo() }; historyVersion++ }

    /** D75: try again to put the saved change on the keyboard (the warning mark is the button). */
    fun retryApply() { say(null); editor.retry() }
}

internal data class BuiltIn(val keyboards: Set<String>, val groups: Set<String>, val buttons: Set<String>, val all: Set<ObjectRef> = emptySet()) {
    fun has(kind: Kind, id: String?) = id != null && ObjectRef(kind, id) in all
}

/** A cell of a group: where a key sits, so "only here" edits and placement edits know which one. */
internal data class Spot(val groupId: String, val row: Int, val column: Int, val keyboardId: String? = null, val contextGroupId: String? = null)
internal data class SharedKeyOrigin(val buttonId: String, val spot: Spot)

/**
 * Where you are (D45): one drill-down from your keyboards (Keyboards › keyboard › group › key) and a library of the
 * shared parts. A plain back stack; the system Back button pops it.
 */
internal sealed interface Route {
    data object KeyboardsHome : Route
    data object Keys : Route
    data object Groups : Route
    data class Key(val buttonId: String, val spot: Spot? = null, val sharedOrigin: SharedKeyOrigin? = null, val scopeConfirmed: Boolean = false) : Route
    data class Group(val groupId: String, val keyboardId: String? = null, val contextGroupId: String? = null, val sharedOrigin: Spot? = null,
                     val selectedCell: Pair<Int, Int>? = null) : Route
    data class Keyboard(val keyboardId: String) : Route
    /** [voice]: D73, start as a recorded-voice key (the recorder opens at once). */
    data class NewKey(val placeAt: Spot? = null, val voice: Boolean = false) : Route
    data class NewGroup(val forKeyboard: String? = null) : Route
    data object NewKeyboard : Route
    data object LibraryHome : Route
    data object Assets : Route
    data object Styles : Route
    data object Feedback : Route
    data object Languages : Route
    data object Phrases : Route
    data object Words : Route
    data object Packs : Route
    /** This phone's suggestion providers and services (D48): device state, not part of any keyboard. */
    data object DeviceServices : Route
    /** D62: settings for every keyboard (key height, feedback, timing). */
    data object Settings : Route
}

// --- Names, in words people use ---------------------------------------------------------------------------------

internal fun keyTitle(b: Button): String = b.name ?: b.presentation.text?.takeIf { it.isNotBlank() } ?: b.presentation.contentDescription ?: b.id
internal fun keyTitle(ws: Workspace, id: String): String = ws.buttons.firstOrNull { it.id == id }?.let(::keyTitle) ?: id
internal fun groupTitle(ws: Workspace, id: String): String {
    ws.groups.firstOrNull { it.id == id }?.let { g ->
        g.name?.let { return it }
        val labels = g.placements.take(4).mapNotNull { p -> ws.buttons.firstOrNull { it.id == p.buttonId }?.presentation?.text?.takeIf { it.isNotBlank() } }
        if (labels.isNotEmpty()) return "Keys: ${labels.joinToString(" · ")}"
    }
    return ws.groupVariants.firstOrNull { it.id == id }?.name ?: readable(null, id)
}
internal fun keyboardTitle(ws: Workspace, id: String): String = ws.keyboards.firstOrNull { it.id == id }?.name ?: id

/** What a key does when tapped, in one phrase. */
internal fun tapSummary(ws: Workspace, b: Button): String = tapAction(ws, b).describe(ws)

/** A key's tap, as an everyday choice (or "something else"). */
internal fun tapAction(ws: Workspace, b: Button): KeyAction =
    KeyAction.of(ws, b.bindings.firstOrNull { it.trigger == Trigger.TAP }?.let { t -> ws.effects.firstOrNull { it.id == t.effectId } })

/** The name a route shows in the "‹ Back to …" row of the screen above it. */
internal fun routeTitle(ws: Workspace, r: Route): String = when (r) {
    Route.KeyboardsHome -> "Keyboards"
    Route.LibraryHome -> "Library"
    Route.Keys -> "Keys"
    Route.Groups -> "Groups"
    is Route.Keyboard -> keyboardTitle(ws, r.keyboardId)
    is Route.Group -> groupTitle(ws, if (ws.groups.any { it.id == r.groupId } || ws.groupVariants.any { it.id == r.groupId }) r.groupId else r.sharedOrigin?.groupId ?: r.groupId)
    is Route.Key -> keyTitle(ws, if (ws.buttons.any { it.id == r.buttonId }) r.buttonId else r.sharedOrigin?.buttonId ?: r.buttonId)
    Route.Assets -> "Pictures & sounds"
    Route.Styles -> "Styles & themes"
    Route.Feedback -> "Feedback"
    Route.Languages -> "Languages"
    Route.Phrases -> "Phrases"
    Route.Words -> "Words"
    Route.Packs -> "Packs"
    Route.DeviceServices -> "Phone services"
    Route.Settings -> "Settings"
    else -> "Back"
}

/** A shared thing's name for people: its given name, else its id made readable (drafts from older versions). */
internal fun readable(name: String?, id: String): String =
    name?.takeIf { it.isNotBlank() } ?: id.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.uppercase() }

/** A language's name: its given name, else the name of its language code in the phone's language. */
internal fun languageTitle(p: dev.mollikey.core.model.LanguageProfile): String =
    p.name?.takeIf { it.isNotBlank() } ?: java.util.Locale.forLanguageTag(p.language).getDisplayName(java.util.Locale.getDefault()).ifBlank { p.id }

/** The groups each key is placed in. */
internal fun groupsByKey(ws: Workspace): Map<String, Set<String>> =
    ws.groups.flatMap { g -> g.placements.map { it.buttonId to g.id } }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }

internal fun plural(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"

// --- Shared pieces ------------------------------------------------------------------------------------------------

/** A symbol with a short word, at least 48 dp to touch, for compact actions across authoring screens. */
@Composable
internal fun CompactIconTextButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    said: String = label,
    enabled: Boolean = true,
    onClick: () -> Unit,
) = TextButton(
    onClick = onClick,
    enabled = enabled,
    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        .let { if (said != label) it.semantics { contentDescription = said } else it },
) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
    Spacer(Modifier.width(6.dp))
    Text(label)
}

/** A screen title with Back; [action] sits on the right. */
@Composable
internal fun ScreenHeader(title: String, subtitle: String? = null, onBack: (() -> Unit)?, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconAction(Icons.AutoMirrored.Filled.ArrowBack, "Back", onClick = onBack)
        // Title and its info take the free width; the screen's menu stays at the edge.
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).padding(start = if (onBack == null) 4.dp else 0.dp).semantics { heading() })
            subtitle?.let { Info(it, title) }
        }
        action()
    }
}

@Composable
internal fun SectionTitle(text: String, info: String? = null) {
    // With an info button, room for its whole 48 dp target: the 40 dp IconButton reaches past its bounds, and the next row covered it.
    Row(Modifier.padding(top = 12.dp, bottom = 2.dp).then(if (info != null) Modifier.heightIn(min = 48.dp) else Modifier), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        info?.let { Info(it, text) }
    }
}

/** One row that opens something: a title, what it is now, and a chevron. The whole row is the target. */
@Composable
internal fun NavRow(title: String, value: String? = null, leading: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        leading?.let { it(); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            value?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * One cascaded setting (D47): the keyboard defines it; a group or key inherits it unless it is set there. Shown as one
 * line (what applies, and where it comes from) and the editor opens only to set or change it here, so a group or key
 * page never looks like a second copy of the keyboard's settings. The same treatment for every cascaded property.
 *
 * [value] is what applies now; [from] where it comes from when inherited ("the keyboard “Cert board”"); [here] names
 * this level ("this group"); [parent] is what "Use … setting" returns to.
 */
@Composable
internal fun Cascaded(title: String, value: String, from: String, here: String, parent: String, setHere: Boolean,
                      onUseParent: () -> Unit, useParentLabel: String = "Use $parent's setting", editor: @Composable ColumnScope.() -> Unit) {
    var open by remember(title, here) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            Text(value, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (setHere) "\u25CF $here" else "\u2191 $from", style = MaterialTheme.typography.labelSmall,
                color = if (setHere) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (setHere) IconAction(Icons.Filled.SettingsBackupRestore, useParentLabel) { open = false; onUseParent() }
        IconAction(if (open) Icons.Filled.ExpandLess else Icons.Filled.Edit, if (open) "Done" else if (setHere) "Change" else "Set for $here") { open = !open }
    }
    if (open) Column(Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 8.dp), content = editor)
}

/** A resolver provenance ("group 'food' override", "theme 'dark'", "default") as words: where a value comes from. */
internal fun sourceWords(ws: Workspace, provenance: String?): String {
    val p = provenance ?: return "the defaults"
    val id = Regex("'([^']*)'").find(p)?.groupValues?.get(1)
    return when {
        p.startsWith("keyboard") -> "the keyboard “${ws.keyboards.firstOrNull { it.id == id }?.let { readable(it.name, it.id) } ?: id}”"
        p.startsWith("group") -> "the group “${ws.groups.firstOrNull { it.id == id }?.let { readable(it.name, it.id) } ?: id}”"
        p.startsWith("theme") -> "the theme" + (ws.themes.firstOrNull { it.id == id }?.let { " “${readable(it.name, it.id)}”" } ?: "")
        p.startsWith("button") -> "this key"
        p.startsWith("the app") -> "the app"
        else -> "the defaults"
    }
}

/** Advanced settings, closed until asked for: what most people never need stays out of the way (progressive disclosure). */
@Composable
internal fun MoreSettings(title: String, content: @Composable ColumnScope.() -> Unit) {
    var open by remember { mutableStateOf(false) }
    HorizontalDivider(Modifier.padding(top = 12.dp))
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { open = !open }
        .semantics { contentDescription = if (open) "Hide $title" else "Show $title" }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null,
            tint = MaterialTheme.colorScheme.primary)
    }
    if (open) Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

/**
 * Under the authoring screens, only when it has something to say (ED084): the last result with Undo (and Redo after
 * an undo), or a problem putting changes on the keyboard. There is no Apply: changes reach the keyboard by themselves.
 */
@Composable
internal fun MessageBar(a: Authoring) {
    val commandFailure = a.message?.takeIf { a.messageIsFailure && it.isNotEmpty() }
    val msg = commandFailure ?: a.applyProblem ?: a.message?.takeIf { it.isNotEmpty() } ?: return
    val problem = commandFailure != null || a.applyProblem != null || msg.startsWith("Not ") || msg.startsWith("Could not")
    Surface(tonalElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                .semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(msg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(vertical = 8.dp),
                color = if (problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            if (problem) Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            if (!problem && a.messageIsUndoable && a.canUndo) IconAction(Icons.AutoMirrored.Filled.Undo, "Undo", enabled = !a.busy) { a.undo() }
        }
    }
}

/** Undo and Redo, always at hand on the authoring screens (D46): each says what it would change. */
@Composable
internal fun HistoryButtons(a: Authoring) {
    // D75: one small mark says whether the keyboard has the latest change (spoken in words, never a toast).
    val (mark, said, tint) = when (a.live) {
        Live.CHECKING -> Triple(Icons.Filled.Sync, "Checking what is on the keyboard", MaterialTheme.colorScheme.onSurfaceVariant)
        Live.ON -> Triple(Icons.Filled.CheckCircle, "On the keyboard", MaterialTheme.colorScheme.primary)
        Live.UPDATING -> Triple(Icons.Filled.Sync, "Updating the keyboard", MaterialTheme.colorScheme.onSurfaceVariant)
        Live.BEHIND -> Triple(Icons.Filled.Warning, "Saved; the keyboard still has the previous version", MaterialTheme.colorScheme.error)
        Live.REPAIR -> Triple(Icons.Filled.Warning, "Fix the draft to update the keyboard", MaterialTheme.colorScheme.error)
        Live.SAVE_REQUIRED -> Triple(Icons.Filled.Warning, "Save an edit to update the keyboard", MaterialTheme.colorScheme.error)
    }
    if (a.live == Live.BEHIND) IconButton(onClick = a::retryApply, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics {
        contentDescription = "$said. Try again"
        liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite
    }) { Icon(mark, contentDescription = null, tint = tint) }
    else Icon(mark, contentDescription = said, tint = tint, modifier = Modifier.padding(horizontal = 6.dp).size(20.dp)
        .semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite })
    IconAction(Icons.AutoMirrored.Filled.Undo, a.undoLabel?.let { "Undo: $it" } ?: "Nothing to undo", enabled = a.canUndo && !a.busy) { a.undo() }
    IconAction(Icons.AutoMirrored.Filled.Redo, a.redoLabel?.let { "Redo: $it" } ?: "Nothing to redo", enabled = a.canRedo && !a.busy) { a.redo() }
}

/**
 * Whether MolliKey is turned on in Android and is the keyboard in use (rechecked whenever the app comes back), so
 * the app never says "you type with this" while another keyboard opens (D46).
 */
@Composable
internal fun rememberImeStatus(): ImeStatus {
    if (androidx.compose.ui.platform.LocalInspectionMode.current) return ImeStatus(true, true)
    val context = androidx.compose.ui.platform.LocalContext.current
    val imm = context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
    var status by remember { mutableStateOf(ImeStatus(true, true)) }
    fun refresh() {
        val enabled = imm.enabledInputMethodList.any { it.packageName == context.packageName }
        val selected = android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.startsWith(context.packageName) == true
        status = ImeStatus(enabled, selected)
    }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        refresh()
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refresh() }
        owner.lifecycle.addObserver(obs); onDispose { owner.lifecycle.removeObserver(obs) }
    }
    return status
}

internal data class ImeStatus(val enabled: Boolean, val selected: Boolean) { val ready get() = enabled && selected }

/** Turn MolliKey on / choose it: the one next step, shown where "you type with this" would otherwise be claimed. */
@Composable
internal fun ImeSetupPrompt(status: ImeStatus) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Keyboard, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(if (!status.enabled) "MolliKey is off" else "Not in use", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Info(if (!status.enabled) "Android doesn't have MolliKey turned on yet, so another keyboard opens when you type."
                else "MolliKey is turned on but another keyboard is in use.", "Keyboard")
            if (!status.enabled) Button(onClick = { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS)) },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)) { Text("Turn on") }
            else Button(onClick = { (context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showInputMethodPicker() },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)) {
                Text("Choose")
            }
        }
    }
}

/**
 * D57: a built-in the person changed says so, and one tap puts it back as the app ships it (undoable). Nothing is
 * shown for a built-in as shipped or for the person's own objects.
 */
@Composable
internal fun RestoreOriginal(a: Authoring, kind: Kind, id: String, what: String) {
    val ref = ObjectRef(kind, id)
    if (ref !in a.edited) return
    Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Built-in, changed by you", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        CompactIconTextButton(Icons.Filled.SettingsBackupRestore, "Restore original", "Put this $what back as the app ships it") {
            a.perform("Restored the original $what.") { a.config.restoreOriginal(ref) }
        }
    }
}

/** Shown on an installed pack's object (D55): it can be used and looked at; changing it starts with your own copy. */
@Composable
internal fun ReadOnlyBanner(what: String, pack: String? = null, onCopy: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Row(Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Lock, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(pack ?: "Built-in", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Info(if (pack != null) "From the pack “$pack”. To change this $what, make your own copy." else "A built-in example. To change this $what, make your own copy.", pack ?: "Built-in")
            Button(onClick = onCopy, modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = "Make a copy" }) {
                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Copy")
            }
        }
    }
}

/** D55: the installed pack an object came from, if any (its name). */
internal fun packOf(ws: Workspace, kind: Kind, id: String): String? =
    ws.packs.firstOrNull { p -> "${kind.name}:$id" in p.objects }
        ?.let { dev.mollikey.core.model.TextSanitizer.stripControlAndBidi(it.name).ifBlank { it.id } }

/** Deleting asks once, saying what goes and what stays; undo can still bring it back. */
@Composable
internal fun ConfirmDelete(title: String, consequence: String, onDismiss: () -> Unit, onDelete: () -> Unit) =
    AlertDialog(onDismissRequest = onDismiss, icon = { Icon(Icons.Filled.Delete, contentDescription = null) }, title = { Text(title) },
        text = { Text(consequence) },
        confirmButton = { TextButton(onClick = onDelete) { Text("Delete") } }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })

/** The first free cell of a group, for "Add to this group" without choosing a cell. */
internal fun freeCell(ws: Workspace, groupId: String): Pair<Int, Int>? = GroupEditing.firstFreeCell(ws, groupId)
