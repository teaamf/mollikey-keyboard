package dev.mollikey.app.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.ConfigurationService
import dev.mollikey.core.config.DraftPublication
import dev.mollikey.core.config.DraftState
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** D46/D75. A visual save and its activation request outlive the screen that started them. */
internal class EditorDrafts(
    private val config: ConfigurationService,
    private val scope: CoroutineScope,
    private val main: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val worker: CoroutineDispatcher = Dispatchers.Default,
    private val applyDelayMs: Long = 600L,
) {
    enum class Live { CHECKING, ON, UPDATING, BEHIND, REPAIR, SAVE_REQUIRED }
    data class View(val draft: DraftState? = null, val live: Live = Live.CHECKING, val problem: String? = null)

    var view by mutableStateOf(View())
        private set
    private val commands = Mutex()
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val changeVersion = AtomicLong()
    private var opened = false
    private var exactRecovery: String? = null
    private var failedSource: String? = null
    private var pending: Job? = null
    private var latestRequest = 0L

    init {
        config.observeDraft(::configurationChanged)
        config.observeActive { configurationChanged() }
        scope.launch(main) {
            for (change in changes) commands.withLock {
                if (opened) read(upgrade = false)
            }
        }
    }

    private fun configurationChanged() {
        changeVersion.incrementAndGet()
        changes.trySend(Unit)
    }

    /** Entering the visual editor can authorize its saved draft. This read belongs to the visible screen. */
    suspend fun load() {
        commands.withLock {
            opened = true
            read(upgrade = true)
        }
    }

    private suspend fun read(upgrade: Boolean) {
        val displayed = view.draft
        val reuse = displayed?.takeIf { !upgrade || it.sourceDigest == exactRecovery }
        val (draft, publication) = withContext(worker) {
            val known = reuse?.let(config::draftPublication)
            if (reuse != null && known != null && known != DraftPublication.SUPERSEDED) {
                (if (upgrade) reuse.copy(notes = emptyList()) else reuse) to known
            } else {
                val current = if (upgrade) config.draft() else config.inspectDraft()
                current to config.draftPublication(current)
            }
        }
        if (draft.sourceDigest != exactRecovery) exactRecovery = null
        show(draft, publication, automatic = upgrade)
    }

    /** Call on the main thread. Only the caller's wait for the result belongs to its screen. */
    fun <T> save(command: () -> T, keepExact: Boolean = false, savedDraft: (T) -> DraftState?) = scope.async(main, start = CoroutineStart.UNDISPATCHED) {
        commands.withLock {
            val (result, saved) = withContext(worker) {
                val result = command()
                result to savedDraft(result)?.let { it to config.draftPublication(it) }
            }
            saved?.let { (draft, publication) ->
                exactRecovery = draft.sourceDigest.takeIf { keepExact }
                show(draft, publication, automatic = true, newSave = true)
            }
            result
        }
    }

    fun retry() {
        if (view.live == Live.BEHIND) view.draft?.let(::schedule)
    }

    private fun show(draft: DraftState, publication: DraftPublication, automatic: Boolean, newSave: Boolean = false) {
        when (publication) {
            DraftPublication.SUPERSEDED -> {
                // A newer write can supersede this snapshot before its own result reaches this view.
                // Keep the current editor mounted until a read can display the newer draft.
                changes.trySend(Unit)
            }
            DraftPublication.REPAIR -> settle(View(draft, Live.REPAIR))
            DraftPublication.SAVE_REQUIRED -> settle(View(draft, Live.SAVE_REQUIRED,
                "Some changes in this preview couldn't be saved. Save an edit to put them on the keyboard."))
            DraftPublication.ON -> settle(View(draft, Live.ON))
            DraftPublication.READY -> {
                val same = view.draft?.sourceDigest == draft.sourceDigest
                val inFlight = view.live == Live.UPDATING && pending?.isActive == true
                val failed = draft.sourceDigest == failedSource && view.live == Live.BEHIND
                if (same && (inFlight || failed && !newSave)) {
                    view = view.copy(draft = draft)
                } else if (automatic) schedule(draft)
                else settle(View(draft, Live.BEHIND, "These changes are saved. Try again to put them on the keyboard."))
            }
        }
    }

    private fun settle(next: View) {
        pending?.cancel()
        ++latestRequest
        failedSource = null
        view = next
    }

    private fun schedule(draft: DraftState) {
        settle(View(draft, Live.UPDATING))
        val request = latestRequest
        pending = scope.launch(main) {
            delay(applyDelayMs)
            val (result, publication, version) = withContext(worker) {
                val result = config.activateIfCurrent(draft)
                val version = changeVersion.get()
                Triple(result, config.draftPublication(draft), version)
            }
            if (request != latestRequest) return@launch
            pending = null
            if (version != changeVersion.get()) {
                changes.trySend(Unit)
                return@launch
            }
            if (publication != DraftPublication.READY) {
                show(draft, publication, automatic = false)
                return@launch
            }
            val problem = when (result) {
                is ActivateResult.Invalid -> result.report.errors.firstOrNull()?.message
                is ActivateResult.Unreadable -> result.message
                is ActivateResult.Failed -> result.message
                else -> null
            }
            failedSource = draft.sourceDigest
            val message = if (result is ActivateResult.Failed && result.storage == ActivateResult.StorageFailure.PUBLISH) {
                result.message
            } else {
                "Your keyboard couldn't be updated" + (problem?.let { ": $it" } ?: ". Try again.")
            }
            view = View(draft, Live.BEHIND, message)
        }
    }
}
