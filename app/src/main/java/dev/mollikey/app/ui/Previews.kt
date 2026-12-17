package dev.mollikey.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.mollikey.app.data.SamplePreviewSessions
import dev.mollikey.app.ime.KeyboardView

@Preview(showBackground = true)
@Composable
internal fun ImeSetupPromptPreview() {
    MaterialTheme {
        Surface(Modifier.padding(12.dp)) {
            Column {
                ImeSetupPrompt(ImeStatus(enabled = false, selected = false))
                SectionTitle("Preview keyboard")
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
internal fun KeyboardViewPreview() {
    MaterialTheme {
        AndroidView(
            modifier = Modifier.fillMaxWidth().height(240.dp),
            factory = { ctx ->
                KeyboardView(ctx, repo = null).apply {
                    session = SamplePreviewSessions.builtInKeyboard()
                }
            },
        )
    }
}
