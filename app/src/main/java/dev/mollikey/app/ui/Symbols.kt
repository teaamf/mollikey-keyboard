package dev.mollikey.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/*
 * D52: the interface works as a mental model, with as few words as possible. Familiar platform symbols stand in for
 * words (a gear, a pencil, a bin, a share arrow); a symbol that could be misread keeps a word or two; every symbol has
 * a spoken name for screen readers. Explanations never sit on the screen: they wait behind a small ⓘ.
 */

/** A familiar symbol as a button: 48 dp to touch, its name spoken. */
@Composable
internal fun IconAction(icon: ImageVector, said: String, enabled: Boolean = true, tint: androidx.compose.ui.graphics.Color? = null, onClick: () -> Unit) =
    // The spoken name sits on the button itself, so the control is one named, tappable thing.
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = said }) {
        Icon(icon, contentDescription = null, tint = tint ?: LocalContentColor.current)
    }

/** A symbol with a short word, for actions whose symbol alone could be misread (Copy, Add…). */
@Composable
internal fun IconTextAction(icon: ImageVector, label: String, said: String = label, enabled: Boolean = true, onClick: () -> Unit) =
    TextButton(onClick = onClick, enabled = enabled, modifier = if (said != label) Modifier.semantics { contentDescription = said } else Modifier) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label)
    }

/** ⓘ: the explanation is there for whoever wants it, and off the screen for everyone else. */
@Composable
internal fun Info(text: String, title: String? = null) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
        Icon(Icons.Outlined.Info, contentDescription = "About ${title ?: "this"}", modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = title?.let { { Text(it) } }, text = { Text(text) },
        confirmButton = { TextButton(onClick = { open = false }) { Text("OK") } })
}

/** A section of a screen: an optional short heading (with its ⓘ), then its content, set apart on a card. */
@Composable
internal fun Section(title: String? = null, info: String? = null, icon: ImageVector? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            if (title != null) Row(verticalAlignment = Alignment.CenterVertically) {
                icon?.let { Icon(it, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(8.dp)) }
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).semantics { heading() })
                info?.let { Info(it, title) }
            }
            content()
        }
    }
}
