package dev.mollikey.core.resolve

import dev.mollikey.core.model.*
import kotlinx.serialization.Serializable

/** Fully resolved visual properties (every field set). */
@Serializable
data class Style(
    val background: String,
    val foreground: String,
    val fontSizeSp: Float,
    val fontWeight: Int,
    val cornerRadiusDp: Float,
    val borderWidthDp: Float,
    val borderColor: String,
    val paddingDp: Float,
)

/** One level of a cascade: a label for explanation plus the sparse properties it contributes. */
data class Layer(val source: String, val props: StyleProperties?)

data class Explained<T>(val value: T, val provenance: Map<String, String>)

/** STYLE-001..005. Per-property sparse merge; most specific non-null wins; deterministic. */
object StyleResolver {
    val DEFAULT_KEY = StyleProperties("#FF2B2B2E", "#FFFFFFFF", 22f, 400, 8f, 0f, "#00000000", 4f)
    val DEFAULT_PRESSED = StyleProperties(background = "#FF4A4A52")
    /** Selected keys get an accent outline by default, so "this is the current choice" never depends on colour alone. */
    val DEFAULT_SELECTED = StyleProperties(borderWidthDp = 2f, borderColor = "#FF7FB0FF")
    val DEFAULT_SURFACE = StyleProperties("#FF141416", "#FFFFFFFF", 16f, 400, 0f, 0f, "#00000000", 0f)

    fun merge(layers: List<Layer>): Explained<Style> {
        val prov = LinkedHashMap<String, String>()
        fun <T> pick(name: String, get: (StyleProperties) -> T?): T {
            var v: T? = null
            for (l in layers) { val p = l.props ?: continue; get(p)?.let { v = it; prov[name] = l.source } }
            return v ?: error("defaults must define $name")
        }
        val s = Style(
            pick("background") { it.background }, pick("foreground") { it.foreground },
            pick("fontSizeSp") { it.fontSizeSp }, pick("fontWeight") { it.fontWeight },
            pick("cornerRadiusDp") { it.cornerRadiusDp }, pick("borderWidthDp") { it.borderWidthDp },
            pick("borderColor") { it.borderColor }, pick("paddingDp") { it.paddingDp },
        )
        return Explained(s, prov)
    }

    /**
     * Layers for a Button, lowest to highest: defaults → theme button style → keyboard override →
     * group profile → group override → button profile → button override → placement background → state-variant
     * override → interaction variant.
     * [interaction] selects pressed/selected/disabled variants from the profile chain.
     */
    fun buttonLayers(
        ix: WorkspaceIndex, keyboard: Keyboard, group: Group, button: Button,
        variantOverride: StyleProperties?, interaction: Interaction, placementBackground: String? = null,
    ): List<Layer> {
        val theme = keyboard.themeId?.let { ix.themes[it] }
        val themeProfile = theme?.buttonStyleId?.let { ix.styleProfiles[it] }
        val groupProfile = group.styleProfileId?.let { ix.styleProfiles[it] }
        val buttonProfile = button.styleProfileId?.let { ix.styleProfiles[it] }
        val layers = mutableListOf(
            Layer("default", DEFAULT_KEY),
            Layer("theme '${theme?.id}'", themeProfile?.normal),
            Layer("keyboard '${keyboard.id}' override", keyboard.styleOverride),
            Layer("group '${group.id}' profile '${groupProfile?.id}'", groupProfile?.normal),
            Layer("group '${group.id}' override", group.styleOverride),
            Layer("button '${button.id}' profile '${buttonProfile?.id}'", buttonProfile?.normal),
            Layer("button '${button.id}' override", button.styleOverride),
            Layer("placement", placementBackground?.let { StyleProperties(background = it) }),
            Layer("button '${button.id}' state variant", variantOverride),
        )
        if (interaction != Interaction.NORMAL) {
            fun pick(p: StyleProfile?) = when (interaction) {
                Interaction.PRESSED -> p?.pressed
                Interaction.SELECTED -> p?.selected
                Interaction.DISABLED -> p?.disabled
                Interaction.NORMAL -> null
            }
            if (interaction == Interaction.PRESSED) layers += Layer("default pressed", DEFAULT_PRESSED)
            if (interaction == Interaction.SELECTED) layers += Layer("default selected", DEFAULT_SELECTED)
            layers += Layer("theme '${theme?.id}' ${interaction.name.lowercase()}", pick(themeProfile))
            layers += Layer("group profile ${interaction.name.lowercase()}", pick(groupProfile))
            layers += Layer("button profile ${interaction.name.lowercase()}", pick(buttonProfile))
        }
        return layers.filter { it.props != null }
    }

    /**
     * Surfaces (the keyboard background, a group's background, a pop-up's) come from the theme only (D37). Keyboard
     * and group profiles and overrides style the *keys* in them; letting them also paint the surface made a group
     * override give keys and background the same colour.
     */
    fun surfaceLayers(ix: WorkspaceIndex, keyboard: Keyboard, group: Group?, popup: Boolean): List<Layer> {
        val theme = keyboard.themeId?.let { ix.themes[it] }
        val base = mutableListOf(
            Layer("default surface", DEFAULT_SURFACE),
            Layer("theme keyboard style", theme?.keyboardStyleId?.let { ix.styleProfiles[it] }?.normal),
        )
        if (group != null) {
            base += Layer("theme ${if (popup) "popup" else "group"} style",
                (if (popup) theme?.popupStyleId else theme?.groupStyleId)?.let { ix.styleProfiles[it] }?.normal)
        }
        return base.filter { it.props != null }
    }
}

enum class Interaction { NORMAL, PRESSED, SELECTED, DISABLED }

/** Resolved interaction timing (all fields set). */
@Serializable
data class Timing(
    val longPressMs: Long, val doubleTapMs: Long, val swipeMinDp: Float, val touchSlopDp: Float,
    val repeatInitialDelayMs: Long, val repeatIntervalMs: Long,
)

object TimingResolver {
    val DEFAULT = InteractionTiming(longPressMs = 450, doubleTapMs = 250, swipeMinDp = 40f, touchSlopDp = 8f,
        repeatInitialDelayMs = 400, repeatIntervalMs = 60)

    fun resolve(keyboard: Keyboard, group: Group, button: Button, app: AppSettings = AppSettings()): Explained<Timing> {
        val chain = listOf("default" to DEFAULT, "the app" to app.interaction, "keyboard '${keyboard.id}'" to keyboard.interaction,
            "group '${group.id}'" to group.interaction, "button '${button.id}'" to button.interaction)
        val prov = LinkedHashMap<String, String>()
        fun <T> pick(name: String, get: (InteractionTiming) -> T?): T {
            var v: T? = null
            for ((src, p) in chain) { p ?: continue; get(p)?.let { v = it; prov[name] = src } }
            return v!!
        }
        return Explained(Timing(pick("longPressMs") { it.longPressMs }, pick("doubleTapMs") { it.doubleTapMs },
            pick("swipeMinDp") { it.swipeMinDp }, pick("touchSlopDp") { it.touchSlopDp },
            pick("repeatInitialDelayMs") { it.repeatInitialDelayMs }, pick("repeatIntervalMs") { it.repeatIntervalMs }), prov)
    }
}

/** Resolved feedback (STYLE-004): all fields set. */
@Serializable
data class Feedback(
    val haptic: Boolean, val hapticStrength: HapticStrength, val sound: Boolean, val speak: Boolean, val pressHighlight: Boolean,
    /** Played instead of the system click when [sound] is on. */
    val soundAssetId: String? = null,
    val spokenSource: SpokenFeedbackSource = SpokenFeedbackSource.DESCRIPTION,
    val speakText: String? = null,
) {
    /**
     * What happens on the press of an enabled key (D38): one cue, decided before and independently of the key's Effect.
     * Spoken feedback names the key from its presentation (or custom text), never the text the Effect will type.
     */
    fun cue(p: Presentation) = FeedbackCue(
        haptic = hapticStrength.takeIf { haptic }, sound = sound, soundAssetId = soundAssetId.takeIf { sound }, spokenText = spokenText(p))

    /** The words spoken for a key showing [p], or null when speech is off or there is nothing to say. */
    fun spokenText(p: Presentation): String? = if (!speak) null else when (spokenSource) {
        SpokenFeedbackSource.DESCRIPTION -> p.contentDescription ?: p.text
        SpokenFeedbackSource.LABEL -> p.text ?: p.contentDescription
        SpokenFeedbackSource.CUSTOM_TEXT -> speakText
    }?.takeIf { it.isNotBlank() }
}

/** One press's feedback, per channel: null or false means that channel stays silent. */
data class FeedbackCue(val haptic: HapticStrength?, val sound: Boolean, val soundAssetId: String?, val spokenText: String?,
    /** The keyboard's language (BCP 47), so speech uses its voice, not the phone's (D64). */
    val languageTag: String? = null)

object FeedbackResolver {
    val DEFAULT = FeedbackProfile(haptic = true, hapticStrength = HapticStrength.LIGHT, sound = false, speak = false,
        spokenSource = SpokenFeedbackSource.DESCRIPTION, pressHighlight = true)

    fun resolve(ix: WorkspaceIndex, keyboard: Keyboard, group: Group, button: Button): Explained<Feedback> {
        val chain = listOf(
            "default" to DEFAULT,
            "the app" to ix.ws.app.feedback,
            "keyboard '${keyboard.id}'" to keyboard.feedbackProfileId?.let { ix.feedbackProfiles[it] },
            "group '${group.id}'" to group.feedbackProfileId?.let { ix.feedbackProfiles[it] },
            "group '${group.id}' override" to group.feedbackOverride,
            "button '${button.id}' profile" to button.feedbackProfileId?.let { ix.feedbackProfiles[it] },
            "button '${button.id}' override" to button.feedbackOverride,
        )
        val prov = LinkedHashMap<String, String>()
        fun <T> pickOrNull(name: String, get: (FeedbackProfile) -> T?): T? {
            var v: T? = null
            for ((src, p) in chain) { p ?: continue; get(p)?.let { v = it; prov[name] = src } }
            return v
        }
        fun <T> pick(name: String, get: (FeedbackProfile) -> T?): T = pickOrNull(name, get)!!
        // The sound played is one choice (a file or the system click): the most specific layer that makes it decides.
        var soundAsset: String? = null
        for ((src, p) in chain) {
            p ?: continue
            if (p.systemClick == true) { soundAsset = null; prov["soundAssetId"] = "$src (system click)" }
            else p.soundAssetId?.let { soundAsset = it; prov["soundAssetId"] = src }
        }
        return Explained(
            Feedback(pick("haptic") { it.haptic }, pick("hapticStrength") { it.hapticStrength }, pick("sound") { it.sound },
                pick("speak") { it.speak }, pick("pressHighlight") { it.pressHighlight }, soundAsset,
                pick("spokenSource") { it.spokenSource }, pickOrNull("speakText") { it.speakText }),
            prov,
        )
    }
}

/**
 * Row height in dp (owner, 15 October): the built-in default → the app → keyboard → group, the most specific that sets
 * one. Keys showing pictures need room, so a group with pictures starts from its own taller default and only its own
 * setting changes it: the app's and keyboard's heights are for rows of letters.
 */
/** D65: a layout's own gaps, else the app's key spacing, else the built-in 4 dp across and 6 dp down. */
object KeySpacingResolver {
    const val DEFAULT_ACROSS_DP = 4f
    const val DEFAULT_DOWN_DP = 6f
    fun across(app: AppSettings, layout: Layout): Float = layout.horizontalGap ?: app.keySpacingDp ?: DEFAULT_ACROSS_DP
    fun down(app: AppSettings, layout: Layout): Float = layout.verticalGap ?: app.keySpacingDp ?: DEFAULT_DOWN_DP
}

object KeyHeightResolver {
    /** Close to Gboard on the same phone (keys 41 dp, rows every 50 dp, measured 15 October), with the 6 dp gap. */
    const val DEFAULT_DP = 44f
    const val PICTURES_DP = 92f
    const val MIN_DP = 24f
    const val MAX_DP = 160f

    fun resolve(app: AppSettings, keyboard: Keyboard, group: Group, hasPictures: Boolean): Explained<Float> {
        val chain = if (hasPictures) listOf("default for keys with pictures" to PICTURES_DP, "group '${group.id}'" to group.keyHeightDp)
        else listOf("default" to DEFAULT_DP, "the app" to app.keyHeightDp, "keyboard '${keyboard.id}'" to keyboard.keyHeightDp,
            "group '${group.id}'" to group.keyHeightDp)
        val (src, v) = chain.last { it.second != null }
        return Explained(v!!, mapOf("keyHeightDp" to src))
    }
}
