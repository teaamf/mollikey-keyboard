package dev.mollikey.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.mollikey.core.config.DraftState
import kotlinx.coroutines.launch

/**
 * The editor when the draft can't be used (D42): never a dead end that points at JSON. It names every problem in
 * words, then offers ways out in the app: restart from the keyboards in use, or from the built-in ones (each confirmed,
 * with what is lost said first). The JSON tab is mentioned last, for those who want to repair it by hand.
 */
@Composable
internal fun DraftProblems(a: Authoring, state: DraftState) {
    var confirm by remember { mutableStateOf<String?>(null) }    // "builtin" or "active"
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val readFailed = state.message != null && state.sourceDigest == null
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Your draft can't be edited as it is", style = MaterialTheme.typography.titleMedium)
        state.message?.let { message ->
            Text(if (readFailed) message else "It can't be read: $message", style = MaterialTheme.typography.bodyMedium)
        }
        if (readFailed) {
            TextButton(onClick = {
                scope.launch {
                    busy = true
                    try { a.load() } finally { busy = false }
                }
            }, enabled = !busy) { Text("Try loading again") }
        }
        val errors = state.report?.errors.orEmpty()
        if (errors.isNotEmpty()) {
            Text("${errors.size} problem${if (errors.size == 1) "" else "s"}:", style = MaterialTheme.typography.bodyMedium)
            errors.take(20).forEach { e -> Text("• ${e.where}: ${e.message} (${e.rule})", style = MaterialTheme.typography.bodySmall) }
            if (errors.size > 20) Text("…and ${errors.size - 20} more.", style = MaterialTheme.typography.bodySmall)
        }
        Info("The keyboard you type with is not affected: it keeps using what is activated.")
        Button(enabled = !busy, onClick = { confirm = "active" }) { Text("Start from the keyboards in use") }
        OutlinedButton(enabled = !busy, onClick = { confirm = "builtin" }) { Text("Start from the built-in keyboards") }
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        if (!readFailed) Info("Or repair it by hand in the JSON tab.")
    }
    confirm?.let { which ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text(if (which == "active") "Start from the keyboards in use?" else "Start from the built-in keyboards?") },
            text = { Text((if (which == "active") "The draft is replaced by a copy of the configuration in use."
                else "The built-in keyboards replace the draft and will be put on the keyboard.") +
                if (readFailed) " MolliKey keeps the unreadable original in its internal storage. Undo starts from the earlier readable changes."
                else " Changes in the draft that were never activated are lost.") },
            confirmButton = { TextButton(onClick = {
                confirm = null; busy = true
                a.recoverDraft(fromActive = which == "active") { failure ->
                    busy = false
                    note = failure ?: if (which == "active") "Couldn't start an editable draft from the keyboards in use."
                        else "Couldn't restore the built-in keyboards."
                }
            }) { Text("Replace the draft") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
    }
}
