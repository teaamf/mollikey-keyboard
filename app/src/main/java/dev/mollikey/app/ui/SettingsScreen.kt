package dev.mollikey.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SettingsBackupRestore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.mollikey.core.model.FeedbackProfile
import dev.mollikey.core.model.HapticStrength
import dev.mollikey.core.model.InteractionTiming
import dev.mollikey.core.model.Workspace
import dev.mollikey.core.resolve.FeedbackResolver
import dev.mollikey.core.resolve.KeyHeightResolver
import dev.mollikey.core.resolve.KeySpacingResolver
import dev.mollikey.core.resolve.TimingResolver
import kotlin.math.roundToInt

/**
 * D62: settings for every keyboard, set once (owner, 15 October). Only the basics people expect from a keyboard's
 * settings; a keyboard, group or key that needs something else sets it on its own page, where it shows as one line
 * "… · ↑ the app" (D47). Each change is one undoable step, and each setting can go back to the default.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(a: Authoring, ws: Workspace) {
    val app = ws.app
    val fb = app.feedback ?: FeedbackProfile()
    val d = FeedbackResolver.DEFAULT
    var query by remember { mutableStateOf("") }
    fun matches(vararg words: String) = query.isBlank() || words.any { it.contains(query.trim(), ignoreCase = true) }
    val showKeys = matches("keys", "key height", "key spacing", "key preview")
    val showTyping = matches("typing", "capitals", "sentence", "auto-capitalize", "capitals at sentence start", "double-space", "period")
    val showFeedback = matches("feedback", "vibrate", "vibration", "haptic", "strength", "sound", "key sound")
    val showTiming = matches("timing", "long press", "long-press", "double tap", "double-tap", "double-tap window", "swipe", "swipe distance", "touch slop", "repeat", "repeat delay", "repeat interval", "delay", "interval")
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        ScreenHeader("Settings", "For every keyboard. A keyboard, group or key can set its own on its page.", onBack = null)
        OutlinedTextField(query, { query = it }, label = { Text("Find a setting") },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            singleLine = true, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))

        if (showKeys) {
            SectionTitle("Keys")
            HeightSetting(app.keyHeightDp, KeyHeightResolver.DEFAULT_DP, "Key height",
                onSet = { h -> a.perform("Key height ${h.roundToInt()} dp.") { a.config.setAppKeyHeight(h) } },
                onDefault = { a.perform("Key height back to the default.") { a.config.setAppKeyHeight(null) } })

            SpacingSetting(app.keySpacingDp,
                onSet = { v -> a.perform("Key spacing ${v.roundToInt()} dp.") { a.config.setAppKeySpacing(v) } },
                onDefault = { a.perform("Key spacing back to the default.") { a.config.setAppKeySpacing(null) } })

            SwitchSetting("Key preview", app.keyPreview != false, own = app.keyPreview != null,
                onChange = { a.perform(if (it) "Key preview on." else "Key preview off.") { a.config.setAppKeyPreview(it) } },
                onDefault = { a.perform("Key preview back to the default.") { a.config.setAppKeyPreview(null) } })
        }

        if (showTyping) {
            SectionTitle("Typing")
            SwitchSetting("Capitals at sentence start", app.autoCapitalize != false, own = app.autoCapitalize != null,
                onChange = { a.perform(if (it) "Capitals at sentence start on." else "Capitals at sentence start off.") { a.config.setAppAutoCapitalize(it) } },
                onDefault = { a.perform("Capitals at sentence start back to the default.") { a.config.setAppAutoCapitalize(null) } })
            SwitchSetting("Double-space inserts period", app.doubleSpacePeriod == true, own = app.doubleSpacePeriod != null,
                onChange = { a.perform(if (it) "Double-space period on." else "Double-space period off.") { a.config.setAppDoubleSpacePeriod(it) } },
                onDefault = { a.perform("Double-space period off.") { a.config.setAppDoubleSpacePeriod(null) } })
        }

        if (showFeedback) {
            SectionTitle("Feedback")
            val haptic = fb.haptic ?: d.haptic!!
            fun setFeedback(done: String, f: FeedbackProfile) = a.perform(done) { a.config.setAppFeedback(f) }
            SwitchSetting("Vibrate", haptic, own = fb.haptic != null,
                onChange = { setFeedback(if (it) "Vibration on." else "Vibration off.", fb.copy(haptic = it)) },
                onDefault = { setFeedback("Vibration back to the default.", fb.copy(haptic = null)) })
            if (haptic) {
                val strength = fb.hapticStrength ?: d.hapticStrength!!
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(start = 8.dp)) {
                    HapticStrength.entries.forEach { s ->
                        FilterChip(selected = strength == s, onClick = { setFeedback("Vibration ${strengthWord(s)}.", fb.copy(hapticStrength = s)) },
                            label = { Text(strengthWord(s)) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                    if (fb.hapticStrength != null) IconAction(Icons.Filled.SettingsBackupRestore, "Use the default strength") {
                        setFeedback("Strength back to the default.", fb.copy(hapticStrength = null)) }
                }
            }
            SwitchSetting("Key sound", fb.sound ?: d.sound!!, own = fb.sound != null,
                onChange = { setFeedback(if (it) "Key sound on." else "Key sound off.", fb.copy(sound = it)) },
                onDefault = { setFeedback("Key sound back to the default.", fb.copy(sound = null)) })
        }

        if (showTiming) {
            SectionTitle("Timing")
            val timing = app.interaction ?: InteractionTiming()
            val dt = TimingResolver.DEFAULT
            NumberSetting("Long press", timing.longPressMs?.toFloat(), dt.longPressMs!!.toFloat(), 200f..1200f, 50f, "ms",
                onSet = { v -> a.perform("Long press after ${v.roundToInt()} ms.") { a.config.setAppInteraction(timing.copy(longPressMs = v.roundToInt().toLong())) } },
                onDefault = { a.perform("Long press back to the default.") { a.config.setAppInteraction(timing.copy(longPressMs = null)) } })
            NumberSetting("Double-tap window", timing.doubleTapMs?.toFloat(), dt.doubleTapMs!!.toFloat(), 150f..650f, 50f, "ms",
                onSet = { v -> a.perform("Double-tap window ${v.roundToInt()} ms.") { a.config.setAppInteraction(timing.copy(doubleTapMs = v.roundToInt().toLong())) } },
                onDefault = { a.perform("Double-tap window back to the default.") { a.config.setAppInteraction(timing.copy(doubleTapMs = null)) } })
            NumberSetting("Swipe distance", timing.swipeMinDp, dt.swipeMinDp!!, 10f..120f, 5f, "dp",
                onSet = { v -> a.perform("Swipe distance ${v.roundToInt()} dp.") { a.config.setAppInteraction(timing.copy(swipeMinDp = v)) } },
                onDefault = { a.perform("Swipe distance back to the default.") { a.config.setAppInteraction(timing.copy(swipeMinDp = null)) } })
            NumberSetting("Touch slop", timing.touchSlopDp, dt.touchSlopDp!!, 4f..40f, 2f, "dp",
                onSet = { v -> a.perform("Touch slop ${v.roundToInt()} dp.") { a.config.setAppInteraction(timing.copy(touchSlopDp = v)) } },
                onDefault = { a.perform("Touch slop back to the default.") { a.config.setAppInteraction(timing.copy(touchSlopDp = null)) } })
            NumberSetting("Repeat delay", timing.repeatInitialDelayMs?.toFloat(), dt.repeatInitialDelayMs!!.toFloat(), 150f..1000f, 50f, "ms",
                onSet = { v -> a.perform("Repeat delay ${v.roundToInt()} ms.") { a.config.setAppInteraction(timing.copy(repeatInitialDelayMs = v.roundToInt().toLong())) } },
                onDefault = { a.perform("Repeat delay back to the default.") { a.config.setAppInteraction(timing.copy(repeatInitialDelayMs = null)) } })
            NumberSetting("Repeat interval", timing.repeatIntervalMs?.toFloat(), dt.repeatIntervalMs!!.toFloat(), 20f..200f, 10f, "ms",
                onSet = { v -> a.perform("Repeat interval ${v.roundToInt()} ms.") { a.config.setAppInteraction(timing.copy(repeatIntervalMs = v.roundToInt().toLong())) } },
                onDefault = { a.perform("Repeat interval back to the default.") { a.config.setAppInteraction(timing.copy(repeatIntervalMs = null)) } })
        }
        if (!showKeys && !showTyping && !showFeedback && !showTiming) Text("No settings match “${query.trim()}”.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
    }
}

private fun strengthWord(s: HapticStrength) = when (s) { HapticStrength.LIGHT -> "Light"; HapticStrength.MEDIUM -> "Medium"; HapticStrength.STRONG -> "Strong" }

/** The inherited gaps differ by direction; the app override deliberately sets both to one value. */
@Composable
private fun SpacingSetting(own: Float?, onSet: (Float) -> Unit, onDefault: () -> Unit) {
    var value by remember(own) { mutableFloatStateOf(own ?: KeySpacingResolver.DEFAULT_ACROSS_DP) }
    var adjusting by remember(own) { mutableStateOf(false) }
    val both = "${value.roundToInt()} dp both directions"
    val caption = if (own == null && !adjusting)
        "Default: ${KeySpacingResolver.DEFAULT_ACROSS_DP.roundToInt()} dp across · ${KeySpacingResolver.DEFAULT_DOWN_DP.roundToInt()} dp down"
    else both
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Key spacing", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Info("Changing spacing sets both directions. A group's grid can set its own gaps. Picture rows keep their own minimum height.", "Spacing and picture rows")
            if (own != null) IconAction(Icons.Filled.SettingsBackupRestore, "Use the default spacing", onClick = onDefault)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(caption, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            // Also lets an accessibility user choose 4/4 from the inherited 4/6 without first moving away from 4.
            if (own == null) TextButton(onClick = { onSet(value) }, modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { contentDescription = "Set both directions to ${value.roundToInt()} dp" }) { Text("Set both") }
        }
        Slider(value, { value = it.roundToInt().toFloat(); adjusting = true }, valueRange = 0f..16f, steps = 15,
            onValueChangeFinished = { if (own == null || value != own) onSet(value) },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).semantics { contentDescription = "Key spacing"; stateDescription = caption })
    }
}

/** Row height in dp: a slider that saves when let go, and the default to go back to. Shared by the app, keyboard and group pages. */
@Composable
internal fun HeightSetting(own: Float?, inherited: Float, title: String, onSet: (Float) -> Unit, onDefault: (() -> Unit)?) =
    NumberSetting(title, own, inherited, 28f..80f, 1f, "dp", onSet, onDefault)

/** A number with a slider: [own] is what's set at this level (null: [inherited] applies); saved once, when let go. */
@Composable
private fun NumberSetting(title: String, own: Float?, inherited: Float, range: ClosedFloatingPointRange<Float>, step: Float, unit: String,
                          onSet: (Float) -> Unit, onDefault: (() -> Unit)?) {
    var v by remember(own, inherited) { mutableFloatStateOf(own ?: inherited) }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text("${v.roundToInt()} $unit", style = MaterialTheme.typography.bodyLarge)
            if (own != null && onDefault != null) IconAction(Icons.Filled.SettingsBackupRestore, "Use the default") { onDefault() }
        }
        val steps = ((range.endInclusive - range.start) / step).roundToInt() - 1
        Slider(v, { v = (it / step).roundToInt() * step }, valueRange = range, steps = steps.coerceAtLeast(0),
            onValueChangeFinished = { if (v != (own ?: inherited)) onSet(v) },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp).semantics { contentDescription = title; stateDescription = "${v.roundToInt()} $unit" })
    }
}

@Composable
internal fun SwitchSetting(title: String, on: Boolean, own: Boolean, onChange: (Boolean) -> Unit, onDefault: () -> Unit) {
    Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        if (own) IconAction(Icons.Filled.SettingsBackupRestore, "Use the default") { onDefault() }
        Switch(on, onChange, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = title })
    }
}
