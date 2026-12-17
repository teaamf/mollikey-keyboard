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
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/** Debug-only inspection registry backing [TestHooks]; absent from release bytecode and ProGuard mappings. */
internal object VariantBridge {
    const val ACTIVE = true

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

    class TouchCounts(var started: Int = 0, var finished: Int = 0)

    class PlatformState(
        @Volatile var lastFeedback: FeedbackCue? = null,
        @Volatile var lastSpeech: String? = null,
        @Volatile var lastNotice: String? = null,
        @Volatile var lastFeedbackSound: String? = null,
    )

    class PluginProbe(val activeToken: () -> Any?, val isGivenUp: () -> Boolean)

    @Volatile internal var liveService: WeakReference<MolliKeyImeService> = WeakReference(null)
    internal val imeProbes = Collections.synchronizedMap(WeakHashMap<MolliKeyImeService, ImeProbe>())
    internal val viewProbes = Collections.synchronizedMap(WeakHashMap<KeyboardView, KeyboardViewProbe>())
    internal val touchCounts = Collections.synchronizedMap(WeakHashMap<KeyboardView, TouchCounts>())
    internal val toolsProbes = Collections.synchronizedMap(WeakHashMap<ToolsPanel, ToolsPanelProbe>())
    internal val platformStates = Collections.synchronizedMap(WeakHashMap<AndroidPlatform, PlatformState>())
    internal val personalWordProbes = Collections.synchronizedMap(WeakHashMap<AndroidPersonalWords, () -> Boolean>())
    internal val spellCheckerProbes = Collections.synchronizedMap(WeakHashMap<AndroidSpellCheckerProvider, () -> Boolean>())
    internal val pluginProbes = Collections.synchronizedMap(WeakHashMap<PluginProvider, PluginProbe>())

    fun attachIme(service: MolliKeyImeService, probe: ImeProbe) {
        imeProbes[service] = probe
        liveService = WeakReference(service)
    }

    fun detachIme(service: MolliKeyImeService) {
        if (liveService.get() === service) liveService = WeakReference(null)
        imeProbes.remove(service)
    }

    fun attachKeyboardView(view: KeyboardView, probe: KeyboardViewProbe) {
        viewProbes[view] = probe
    }

    fun recordTouchDown(view: KeyboardView) {
        synchronized(touchCounts) { touchCounts.getOrPut(view) { TouchCounts() }.started++ }
    }

    fun recordTouchEnd(view: KeyboardView) {
        synchronized(touchCounts) { touchCounts.getOrPut(view) { TouchCounts() }.finished++ }
    }

    fun onImeLaidOut(view: KeyboardView, context: Context) {
        // Debug builds: where the cold-start harness should tap (a key position, never typed text).
        viewProbes[view]?.keyCenterOnScreen("a")?.let { (x, y) ->
            Readiness.debugNote(context, "IME key a at ${x.toInt()},${y.toInt()}")
        }
    }

    fun attachToolsPanel(panel: ToolsPanel, probe: ToolsPanelProbe) {
        toolsProbes[panel] = probe
    }

    private fun platformState(platform: AndroidPlatform): PlatformState =
        synchronized(platformStates) { platformStates.getOrPut(platform) { PlatformState() } }

    fun recordFeedback(platform: AndroidPlatform, cue: FeedbackCue) {
        platformState(platform).lastFeedback = cue
    }

    fun recordSpeech(platform: AndroidPlatform, text: String) {
        platformState(platform).lastSpeech = text
    }

    fun recordNotice(platform: AndroidPlatform, message: String) {
        platformState(platform).lastNotice = message
    }

    fun recordFeedbackSound(platform: AndroidPlatform, assetId: String) {
        platformState(platform).lastFeedbackSound = assetId
    }

    fun attachPersonalWords(provider: AndroidPersonalWords, isObserving: () -> Boolean) {
        personalWordProbes[provider] = isObserving
    }

    fun attachSpellChecker(provider: AndroidSpellCheckerProvider, isGivenUp: () -> Boolean) {
        spellCheckerProbes[provider] = isGivenUp
    }

    fun attachPluginProvider(provider: PluginProvider, activeToken: () -> Any?, isGivenUp: () -> Boolean) {
        pluginProbes[provider] = PluginProbe(activeToken, isGivenUp)
    }
}
