package dev.mollikey.app

import android.content.Context
import android.graphics.RectF
import android.view.View
import android.widget.LinearLayout
import dev.mollikey.app.bridge.AndroidPersonalWords
import dev.mollikey.app.bridge.AndroidSpellCheckerProvider
import dev.mollikey.app.bridge.PluginProvider
import dev.mollikey.app.ime.AndroidPlatform
import dev.mollikey.app.ime.KeyboardView
import dev.mollikey.app.ime.MolliKeyImeService
import dev.mollikey.app.ime.ToolsPanel
import dev.mollikey.core.bridge.AssistItem
import dev.mollikey.core.bridge.Bridges
import dev.mollikey.core.resolve.FeedbackCue
import dev.mollikey.core.runtime.KeyboardSession

/** Release variant stubs: [ACTIVE] is a compile-time `false`, eliminating all instrumentation hooks from release bytecode. */
internal object VariantBridge {
    const val ACTIVE = false

    class ImeProbe(
        val pluginOpen: () -> Boolean,
        val keyboardView: () -> KeyboardView?,
        val currentSession: () -> KeyboardSession?,
        val toolsPanel: () -> ToolsPanel?,
        val toolsBusy: () -> Boolean,
        val closeToolsPanel: () -> Unit,
        val selection: () -> Pair<Int, Int>,
        val platform: () -> AndroidPlatform?,
        val candidateRow: () -> LinearLayout?,
        val shownItems: () -> List<AssistItem>?,
        val autofillChips: () -> List<View>,
        val candidateRail: () -> LinearLayout?,
        val switchedOn: () -> List<String>,
        val resourcesOn: () -> List<String>,
        val bridges: () -> Bridges?,
    )

    class KeyboardViewProbe(
        val keyCenterOnScreen: (String) -> Pair<Float, Float>?,
        val keyBounds: (String) -> RectF?,
        val previewLabel: () -> String?,
    )

    class ToolsPanelProbe(
        val toggleEditing: () -> Unit,
        val tap: (String) -> Unit,
        val tiles: () -> List<Pair<String, Boolean>>,
        val keyboardChipCenter: (String) -> Pair<Float, Float>?,
    )

    fun attachIme(service: MolliKeyImeService, probe: ImeProbe) {}
    fun detachIme(service: MolliKeyImeService) {}
    fun attachKeyboardView(view: KeyboardView, probe: KeyboardViewProbe) {}
    fun recordTouchDown(view: KeyboardView) {}
    fun recordTouchEnd(view: KeyboardView) {}
    fun onImeLaidOut(view: KeyboardView, context: Context) {}
    fun attachToolsPanel(panel: ToolsPanel, probe: ToolsPanelProbe) {}
    fun recordFeedback(platform: AndroidPlatform, cue: FeedbackCue) {}
    fun recordSpeech(platform: AndroidPlatform, text: String) {}
    fun recordNotice(platform: AndroidPlatform, message: String) {}
    fun recordFeedbackSound(platform: AndroidPlatform, assetId: String) {}
    fun attachPersonalWords(provider: AndroidPersonalWords, isObserving: () -> Boolean) {}
    fun attachSpellChecker(provider: AndroidSpellCheckerProvider, isGivenUp: () -> Boolean) {}
    fun attachPluginProvider(provider: PluginProvider, activeToken: () -> Any?, isGivenUp: () -> Boolean) {}
}
