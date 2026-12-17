package dev.mollikey.core.compile

import dev.mollikey.core.model.*
import dev.mollikey.core.resolve.*
import dev.mollikey.core.validation.Reachability
import dev.mollikey.core.validation.ValidationReport
import dev.mollikey.core.validation.Validator
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import java.security.MessageDigest

/** Immutable runtime model (ACT-001). Everything the IME needs, with cascades already resolved. */
@Serializable
data class CompiledBundle(
    val schemaVersion: Int,
    val keyboards: List<CompiledKeyboard>,
    val effects: Map<String, Effect>,
    val states: Map<String, StateDef>,
    val assets: Map<String, Asset>,
    val payloads: Map<String, CommunicationPayload>,
    val deliveryPolicies: Map<String, DeliveryPolicy>,
    val languageProfiles: Map<String, LanguageProfile>,
    val writingSystems: Map<String, WritingSystem>,
    /** D66: show a preview of the pressed key (the app's setting). */
    val keyPreview: Boolean = false,
    /** D67: capitals where a sentence starts (the app's setting). */
    val autoCapitalize: Boolean = false,
    /** G10: double-space inserts ". " after a word (the app's opt-in setting). Omitted when false to preserve format-17 digests. */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val doubleSpacePeriod: Boolean = false,
    /** Compiled-output format. Bump whenever compiled semantics change, so stored generations are rebuilt (ACT-006). */
    val format: Int = FORMAT,
) {
    fun keyboard(id: String?) = keyboards.firstOrNull { it.id == id } ?: keyboards.first()

    companion object {
        /** 2: per-key interaction timing and REPEAT. 3: Navigate without state assignment. 4: selected/disabled styles. 5: feedback sound asset. 6: spoken feedback source.
         * 7: multi-condition variants, sparse variant presentation (D35). 8: surfaces from the theme only (D37).
         * 9: toolbar (D50). 10: language rules (D53). 11: row height and the app level of the cascades (D62). 12: app key spacing (D65). 13: key preview (D66). 14: auto-capitalisation (D67). 15: the contextual bar (D72). 16: horizontal subdivision preserves popup sizing. 17: sparse state-style assignments. */
        const val FORMAT = 17
    }
}

@Serializable
data class CompiledKeyboard(
    val id: String,
    val name: String,
    val initialGroupId: String,
    val navigableGroupIds: List<String>,
    val groups: Map<String, CompiledGroup>,
    val stateIds: List<String>,
    val languageProfileId: String?,
    val surface: Style,
    val candidateStyle: Style,
    /** The group shown as the toolbar in the bar above the keys (D50); compiled with the keyboard's other groups. */
    val toolbarGroupId: String? = null,
    /** D72: every toolbar key shows all the time. */
    val barSteady: Boolean = false,
)

@Serializable
data class CompiledGroup(
    val id: String,
    val rows: Int,
    val columns: Int,
    val horizontalGap: Float,
    val verticalGap: Float,
    val padding: Float,
    /** Height of one row of keys, in dp, resolved app → keyboard → group (D62). */
    val rowHeightDp: Float = KeyHeightResolver.DEFAULT_DP,
    val direction: HorizontalDirection,
    val surface: Style,
    val popupSurface: Style,
    val keys: List<CompiledKey>,
    /** Horizontal subdivision preserves popup width when saved coordinates are refined. */
    val columnScale: Int = 1,
) {
    /** Dimensions use the caller's scale (dp in core, pixels in Android). Refinement must not enlarge popups. */
    fun popupWidth(anchorWidth: Float, dpScale: Float): Float {
        val gap = horizontalGap * dpScale
        return columns.toFloat() / columnScale * (anchorWidth + gap) - gap + padding * dpScale * 2
    }
}

/**
 * A key's appearance and behavior in one state. The interaction styles are all compiled, so none is silently ignored:
 * [selectedStyle] applies when the key's action would choose what is already current, [disabledStyle] when its action
 * cannot run now (see `KeyboardSession.status`).
 */
@Serializable
data class KeyFace(
    val presentation: Presentation,
    val bindings: Map<Trigger, String>,
    val style: Style,
    val pressedStyle: Style,
    val selectedStyle: Style,
    val disabledStyle: Style,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val stepDistancesDp: Map<Trigger, Float> = emptyMap(),
)

@Serializable
data class CompiledVariant(
    val condition: StateCondition, val presentation: Presentation?, val bindings: Map<Trigger, String>?,
    val style: Style?, val pressedStyle: Style?, val selectedStyle: Style? = null, val disabledStyle: Style? = null,
    val andWhen: List<StateCondition> = emptyList(),
    /** Which fields the variant actually assigns, even when their resolved value equals the inherited one. */
    val authoredStyle: StyleProperties? = null,
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val stepDistancesDp: Map<Trigger, Float> = emptyMap(),
) {
    fun matches(state: Map<String, String>) = state[condition.stateId] == condition.value && andWhen.all { state[it.stateId] == it.value }
}

@Serializable
data class CompiledKey(
    val buttonId: String,
    val row: Int,
    val column: Int,
    val rowSpan: Int,
    val columnSpan: Int,
    val base: KeyFace,
    val variants: List<CompiledVariant>,
    val feedback: Feedback,
    val timing: Timing,
    /** D72: when this key shows in a contextual bar (the Button's [Button.barWhen]); null: always. */
    val barWhen: List<BarMoment>? = null,
) {
    /**
     * D35: base, then every matching variant on top, field by field (presentation fields, bindings per trigger, style).
     * Matching variants never disagree (VAL-025), so their order cannot change the result.
     */
    fun face(state: Map<String, String>): KeyFace {
        val matching = variants.filter { it.matches(state) }
        if (matching.isEmpty()) return base
        val bindings = HashMap(base.bindings)
        val stepDistancesDp = HashMap(base.stepDistancesDp)
        for (v in matching) {
            v.bindings?.let { bindings.putAll(it) }
            stepDistancesDp.putAll(v.stepDistancesDp)
        }
        fun mergeStyle(baseStyle: Style, resolved: (CompiledVariant) -> Style?): Style {
            if (matching.size == 1) return resolved(matching.single()) ?: baseStyle
            var value = baseStyle
            for (v in matching) {
                val layer = resolved(v) ?: continue
                // Old compiled objects have no mask. Stored generations are rebuilt from source by the format gate.
                val authored = v.authoredStyle ?: return matching.firstNotNullOfOrNull(resolved) ?: baseStyle
                value = value.withAuthoredValuesFrom(layer, authored)
            }
            return value
        }
        return KeyFace(
            presentation = matching.fold(base.presentation) { p, v -> p.overriddenBy(v.presentation) },
            bindings = bindings,
            style = mergeStyle(base.style) { it.style },
            pressedStyle = mergeStyle(base.pressedStyle) { it.pressedStyle },
            selectedStyle = mergeStyle(base.selectedStyle) { it.selectedStyle },
            disabledStyle = mergeStyle(base.disabledStyle) { it.disabledStyle },
            stepDistancesDp = stepDistancesDp,
        )
    }

    /** A compiled variant's values already include transient precedence, but only its authored fields contribute. */
    private fun Style.withAuthoredValuesFrom(resolved: Style, authored: StyleProperties) = Style(
        background = if (authored.background != null) resolved.background else background,
        foreground = if (authored.foreground != null) resolved.foreground else foreground,
        fontSizeSp = if (authored.fontSizeSp != null) resolved.fontSizeSp else fontSizeSp,
        fontWeight = if (authored.fontWeight != null) resolved.fontWeight else fontWeight,
        cornerRadiusDp = if (authored.cornerRadiusDp != null) resolved.cornerRadiusDp else cornerRadiusDp,
        borderWidthDp = if (authored.borderWidthDp != null) resolved.borderWidthDp else borderWidthDp,
        borderColor = if (authored.borderColor != null) resolved.borderColor else borderColor,
        paddingDp = if (authored.paddingDp != null) resolved.paddingDp else paddingDp,
    )
}

sealed class CompileResult {
    data class Ok(val bundle: CompiledBundle, val hash: String, val json: String, val report: ValidationReport) : CompileResult()
    data class Rejected(val report: ValidationReport) : CompileResult()
}

object Compiler {
    fun compile(ws: Workspace): CompileResult = compile(ws, Validator.validate(ws))

    /** Rebuild a derivative of verified published source with its original face admission rules. */
    internal fun recompilePublished(ws: Workspace): CompileResult = compile(ws, Validator.validatePublishedSource(ws))

    private fun compile(ws: Workspace, report: ValidationReport): CompileResult {
        if (!report.isActivatable) return CompileResult.Rejected(report)
        if (ws.keyboards.isEmpty()) return CompileResult.Rejected(
            ValidationReport(report.issues + dev.mollikey.core.validation.Issue("VAL-003", dev.mollikey.core.validation.Severity.ERROR, "workspace", "No keyboards to activate")))
        val ix = WorkspaceIndex(ws)
        val keyboards = ws.keyboards.map { compileKeyboard(ix, it) }
        val reach = Reachability.compute(ix)
        val usedEffects = reach.effects
        val bundle = CompiledBundle(
            schemaVersion = ws.schemaVersion,
            keyboards = keyboards,
            effects = ix.effects.filterKeys { it in usedEffects }.toSortedMap(),
            states = ix.states.filterKeys { it in reach.states }.toSortedMap(),
            assets = ix.assets.toSortedMap(),
            payloads = ix.payloads.toSortedMap(),
            deliveryPolicies = ix.deliveryPolicies.toSortedMap(),
            languageProfiles = ix.languageProfiles.toSortedMap(),
            writingSystems = ix.writingSystems.toSortedMap(),
            keyPreview = ws.app.keyPreview != false,   // D77: on unless turned off
            autoCapitalize = ws.app.autoCapitalize != false,
            doubleSpacePeriod = ws.app.doubleSpacePeriod == true,
        )
        val json = encode(bundle)
        return CompileResult.Ok(bundle, sha256(json), json, report)
    }

    fun encode(b: CompiledBundle): String = Codec.canonical.encodeToString(CompiledBundle.serializer(), b)
    fun decode(json: String): CompiledBundle = Codec.canonical.decodeFromString(CompiledBundle.serializer(), json)

    fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun compileKeyboard(ix: WorkspaceIndex, k: Keyboard): CompiledKeyboard {
        val r = Reachability.forKeyboard(ix, k)
        val groups = r.groups.filter(ix::isGroupLike)
            .mapNotNull { gid -> ix.resolveGroup(gid)?.let { gid to compileGroup(ix, k, it) } }
            .toMap(sortedMapOf())
        val theme = k.themeId?.let { ix.themes[it] }
        val candidate = StyleResolver.merge(listOfNotNull(
            Layer("default", StyleResolver.DEFAULT_KEY.copy(background = "#00000000", fontSizeSp = 20f)),
            Layer("theme candidate", theme?.candidateStyleId?.let { ix.styleProfiles[it] }?.normal),
        ).filter { it.props != null }).value
        return CompiledKeyboard(
            id = k.id, name = k.name ?: k.id, initialGroupId = k.groupIds.first(), navigableGroupIds = k.groupIds,
            groups = groups, stateIds = k.stateIds, languageProfileId = k.languageProfileId,
            surface = StyleResolver.merge(StyleResolver.surfaceLayers(ix, k, null, false)).value,
            candidateStyle = candidate,
            toolbarGroupId = k.toolbarGroupId,
            barSteady = k.barSteady,
        )
    }

    private fun compileGroup(ix: WorkspaceIndex, k: Keyboard, rg: ResolvedGroup): CompiledGroup {
        val g = rg.group
        val layout = ix.layouts.getValue(g.layoutId)
        val keys = g.placements.map { p ->
            val b = ix.button(p.buttonId, rg.derivedButtons)!!
            fun style(variant: StyleProperties?, interaction: Interaction) =
                StyleResolver.merge(StyleResolver.buttonLayers(ix, k, g, b, variant, interaction, p.background)).value
            CompiledKey(
                buttonId = p.buttonId, row = p.row, column = p.column, rowSpan = p.rowSpan, columnSpan = p.columnSpan,
                base = KeyFace(b.presentation, b.bindings.associate { it.trigger to it.effectId }.toSortedMap(),
                    style(null, Interaction.NORMAL), style(null, Interaction.PRESSED),
                    style(null, Interaction.SELECTED), style(null, Interaction.DISABLED), b.bindings.stepDistances()),
                variants = b.stateVariants.map { v ->
                    CompiledVariant(v.condition, v.presentation, v.bindings?.associate { it.trigger to it.effectId }?.toSortedMap(),
                        v.styleOverride?.let { style(it, Interaction.NORMAL) }, v.styleOverride?.let { style(it, Interaction.PRESSED) },
                        v.styleOverride?.let { style(it, Interaction.SELECTED) }, v.styleOverride?.let { style(it, Interaction.DISABLED) },
                        andWhen = v.andWhen, authoredStyle = v.styleOverride, stepDistancesDp = v.bindings.orEmpty().stepDistances())
                },
                feedback = FeedbackResolver.resolve(ix, k, g, b).value,
                timing = TimingResolver.resolve(k, g, b, ix.ws.app).value,
                barWhen = b.barWhen,
            )
        }
        return CompiledGroup(
            id = g.id, rows = layout.rows, columns = layout.columns, horizontalGap = KeySpacingResolver.across(ix.ws.app, layout),
            verticalGap = KeySpacingResolver.down(ix.ws.app, layout), padding = layout.padding, direction = layout.horizontalDirection,
            rowHeightDp = KeyHeightResolver.resolve(ix.ws.app, k, g, keys.any { it.base.presentation.imageAssetId != null }).value,
            surface = StyleResolver.merge(StyleResolver.surfaceLayers(ix, k, g, false)).value,
            popupSurface = StyleResolver.merge(StyleResolver.surfaceLayers(ix, k, g, true)).value,
            keys = keys,
            columnScale = layout.columnScale,
        )
    }

    private fun List<Binding>.stepDistances(): Map<Trigger, Float> =
        mapNotNull { binding -> binding.stepDistanceDp?.let { binding.trigger to it } }.toMap(sortedMapOf())

    /** Explain facility (STYLE-005): where each resolved style/feedback value of a button in a group comes from. */
    fun explain(ws: Workspace, keyboardId: String, groupId: String, buttonId: String, state: Map<String, String> = emptyMap(),
                position: Pair<Int, Int>? = null): Map<String, String>? {
        val ix = WorkspaceIndex(ws)
        val k = ix.keyboards[keyboardId] ?: return null
        val rg = ix.resolveGroup(groupId) ?: return null
        val b = ix.button(buttonId, rg.derivedButtons) ?: return null
        var variant: StyleProperties? = null
        for (v in b.stateVariants) {
            val style = v.styleOverride ?: continue
            if (!v.conditions.all { state[it.stateId] == it.value }) continue
            variant = variant?.overriddenBy(style) ?: style
            if (ws.schemaVersion < Workspace.SPARSE_VARIANT_STYLE_SCHEMA) break
        }
        val placement = position?.let { (row, column) ->
            rg.group.placements.firstOrNull { it.row == row && it.column == column && it.buttonId == buttonId }
        }
        val s = StyleResolver.merge(StyleResolver.buttonLayers(ix, k, rg.group, b, variant, Interaction.NORMAL, placement?.background))
        val f = FeedbackResolver.resolve(ix, k, rg.group, b)
        val t = TimingResolver.resolve(k, rg.group, b, ws.app)
        val h = KeyHeightResolver.resolve(ws.app, k, rg.group, rg.group.placements.any { p -> ix.button(p.buttonId, rg.derivedButtons)?.presentation?.imageAssetId != null })
        return s.provenance.mapKeys { "style.${it.key}" } + f.provenance.mapKeys { "feedback.${it.key}" } +
            t.provenance.mapKeys { "interaction.${it.key}" } + h.provenance.mapKeys { "layout.${it.key}" }
    }
}
