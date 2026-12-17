package dev.mollikey.app

import android.graphics.RectF
import android.widget.TextView
import androidx.core.view.isVisible
import dev.mollikey.app.bridge.AndroidPersonalWords
import dev.mollikey.app.bridge.AndroidSpellCheckerProvider
import dev.mollikey.app.bridge.PluginProvider
import dev.mollikey.app.ime.AndroidPlatform
import dev.mollikey.app.ime.KeyboardView
import dev.mollikey.app.ime.MolliKeyImeService
import dev.mollikey.core.bridge.Bridges
import dev.mollikey.core.resolve.FeedbackCue
import dev.mollikey.core.runtime.KeyboardSession

/** Debug-only hooks consumed by unit and instrumented tests (absent from release APK/mapping). */
object TestHooks {
    fun ime(): MolliKeyImeService? = VariantBridge.liveService.get()

    fun keyboardView(service: MolliKeyImeService): KeyboardView? =
        VariantBridge.imeProbes[service]?.keyboardView?.invoke()

    fun currentSession(service: MolliKeyImeService): KeyboardSession? =
        VariantBridge.imeProbes[service]?.currentSession?.invoke()

    fun keyCenterOnScreen(service: MolliKeyImeService, label: String): Pair<Float, Float>? =
        keyboardView(service)?.let { keyCenterOnScreen(it, label) }

    fun keyBounds(service: MolliKeyImeService, label: String): RectF? =
        keyboardView(service)?.let { keyBounds(it, label) }

    fun keyCenterOnScreen(view: KeyboardView, label: String): Pair<Float, Float>? =
        VariantBridge.viewProbes[view]?.keyCenterOnScreen(label)

    fun keyBounds(view: KeyboardView, label: String): RectF? =
        VariantBridge.viewProbes[view]?.keyBounds(label)

    fun touchesStarted(view: KeyboardView): Int =
        synchronized(VariantBridge.touchCounts) { VariantBridge.touchCounts[view]?.started ?: 0 }

    fun touchesFinished(view: KeyboardView): Int =
        synchronized(VariantBridge.touchCounts) { VariantBridge.touchCounts[view]?.finished ?: 0 }

    fun previewShown(view: KeyboardView): String? =
        VariantBridge.viewProbes[view]?.previewLabel?.invoke()

    fun toolsPanel(service: MolliKeyImeService): List<Pair<String, Boolean>>? {
        val panel = VariantBridge.imeProbes[service]?.toolsPanel?.invoke() ?: return null
        return VariantBridge.toolsProbes[panel]?.tiles?.invoke()
    }

    fun toggleTool(service: MolliKeyImeService, name: String) {
        val panel = VariantBridge.imeProbes[service]?.toolsPanel?.invoke() ?: return
        VariantBridge.toolsProbes[panel]?.tap?.invoke(name)
    }

    fun toolsPanelEditing(service: MolliKeyImeService) {
        val panel = VariantBridge.imeProbes[service]?.toolsPanel?.invoke() ?: return
        VariantBridge.toolsProbes[panel]?.toggleEditing?.invoke()
    }

    fun toolsBusy(service: MolliKeyImeService): Boolean =
        VariantBridge.imeProbes[service]?.toolsBusy?.invoke() ?: false

    fun closeToolsPanel(service: MolliKeyImeService) {
        VariantBridge.imeProbes[service]?.closeToolsPanel?.invoke()
    }

    fun keyboardChipCenter(service: MolliKeyImeService, name: String): Pair<Float, Float>? {
        val panel = VariantBridge.imeProbes[service]?.toolsPanel?.invoke() ?: return null
        return VariantBridge.toolsProbes[panel]?.keyboardChipCenter?.invoke(name)
    }

    fun selection(service: MolliKeyImeService): Pair<Int, Int> =
        VariantBridge.imeProbes[service]?.selection?.invoke() ?: (-1 to -1)

    fun lastNotice(service: MolliKeyImeService): String? =
        VariantBridge.imeProbes[service]?.platform?.invoke()?.let(::lastNotice)

    fun lastFeedbackSound(service: MolliKeyImeService): String? =
        VariantBridge.imeProbes[service]?.platform?.invoke()?.let(::lastFeedbackSound)

    fun lastFeedback(service: MolliKeyImeService): FeedbackCue? =
        VariantBridge.imeProbes[service]?.platform?.invoke()?.let(::lastFeedback)

    fun lastSpeech(service: MolliKeyImeService): String? =
        VariantBridge.imeProbes[service]?.platform?.invoke()?.let(::lastSpeech)

    fun lastFeedbackSound(platform: AndroidPlatform): String? =
        VariantBridge.platformStates[platform]?.lastFeedbackSound

    fun lastFeedback(platform: AndroidPlatform): FeedbackCue? =
        VariantBridge.platformStates[platform]?.lastFeedback

    fun lastSpeech(platform: AndroidPlatform): String? =
        VariantBridge.platformStates[platform]?.lastSpeech

    fun lastNotice(platform: AndroidPlatform): String? =
        VariantBridge.platformStates[platform]?.lastNotice

    fun candidateCenterOnScreen(service: MolliKeyImeService, text: String): Pair<Float, Float>? {
        val row = VariantBridge.imeProbes[service]?.candidateRow?.invoke() ?: return null
        for (i in 0 until row.childCount) {
            val v = row.getChildAt(i) as? TextView ?: continue
            if ((v.text.toString() == text || (v.text.isEmpty() && v.contentDescription?.toString() == text)) && v.isShown && v.width > 0) {
                val loc = IntArray(2)
                v.getLocationOnScreen(loc)
                return loc[0] + v.width / 2f to loc[1] + v.height / 2f
            }
        }
        return null
    }

    fun strip(service: MolliKeyImeService): List<String> =
        VariantBridge.imeProbes[service]?.shownItems?.invoke().orEmpty().map { it.text }

    fun bar(service: MolliKeyImeService): List<String> {
        val row = VariantBridge.imeProbes[service]?.candidateRow?.invoke() ?: return emptyList()
        return (0 until row.childCount).mapNotNull {
            (row.getChildAt(it) as? TextView)?.let { v ->
                v.text?.toString()?.takeIf { t -> t.isNotEmpty() } ?: v.contentDescription?.toString()
            }
        }
    }

    fun autofillChipCenter(service: MolliKeyImeService): Pair<Float, Float>? {
        val probe = VariantBridge.imeProbes[service] ?: return null
        val row = probe.candidateRow() ?: return null
        return probe.autofillChips().firstOrNull { it.parent === row && it.width > 0 }?.let { v ->
            val at = IntArray(2)
            v.getLocationOnScreen(at)
            (at[0] + v.width / 2f) to (at[1] + v.height / 2f)
        }
    }

    fun autofillChipsShown(service: MolliKeyImeService): Int {
        val probe = VariantBridge.imeProbes[service] ?: return 0
        val row = probe.candidateRow() ?: return 0
        return probe.autofillChips().count { it.parent === row }
    }

    fun stripShown(service: MolliKeyImeService): Boolean =
        VariantBridge.imeProbes[service]?.candidateRail?.invoke()?.isVisible == true

    fun switchedOn(service: MolliKeyImeService): List<String> =
        VariantBridge.imeProbes[service]?.switchedOn?.invoke().orEmpty()

    fun resourcesOn(service: MolliKeyImeService): List<String> =
        VariantBridge.imeProbes[service]?.resourcesOn?.invoke().orEmpty()

    fun bridges(service: MolliKeyImeService): Bridges? =
        VariantBridge.imeProbes[service]?.bridges?.invoke()

    fun pluginOpen(service: MolliKeyImeService): Boolean =
        VariantBridge.imeProbes[service]?.pluginOpen?.invoke() ?: false

    fun isObserving(provider: AndroidPersonalWords): Boolean =
        VariantBridge.personalWordProbes[provider]?.invoke() ?: false

    fun isGivenUp(provider: AndroidSpellCheckerProvider): Boolean =
        VariantBridge.spellCheckerProbes[provider]?.invoke() ?: false

    fun isGivenUp(provider: PluginProvider): Boolean =
        VariantBridge.pluginProbes[provider]?.isGivenUp?.invoke() ?: false

    fun activeReplyToken(provider: PluginProvider): Any? =
        VariantBridge.pluginProbes[provider]?.activeToken?.invoke()
}
