package dev.mollikey.app.ui

import android.content.Intent
import android.os.Build
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.automirrored.filled.ShortText
import androidx.compose.material.icons.filled.Spellcheck
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.mollikey.app.bridge.AndroidSpellCheckerProvider
import dev.mollikey.core.bridge.Availability
import dev.mollikey.core.bridge.BridgeSettings
import dev.mollikey.core.bridge.Capability
import dev.mollikey.core.bridge.ContextNeed
import dev.mollikey.core.bridge.Disclosure
import dev.mollikey.core.bridge.ImplementationKind
import dev.mollikey.core.bridge.Provider
import dev.mollikey.core.bridge.WordListSuggestions
import dev.mollikey.core.model.Workspace

/**
 * Device services (D48): which provider this phone uses for each capability, and what each one does with your text.
 * Device state, not something you build: it is kept with the phone and never goes into keyboards or their exports.
 * Organised by capability, not by vendor.
 */
@Composable
internal fun DeviceServicesScreen(a: Authoring, ws: Workspace) {
    val context = LocalContext.current
    val spell = remember { AndroidSpellCheckerProvider(context) }
    val personal = remember { dev.mollikey.app.bridge.AndroidPersonalWords(context) }
    val plugins = remember { dev.mollikey.app.bridge.PluginProvider.discover(context) }
    DisposableEffect(Unit) { onDispose { personal.close(); spell.close(); plugins.forEach { it.close() } } }
    val providers: List<Provider> = remember(ws) { listOf(dev.mollikey.core.bridge.WordEngine({ null }, ws.payloads.mapNotNull { it.text }), personal, spell) + plugins }
    var vocabulary by remember { mutableStateOf("Checking local vocabulary…") }
    androidx.compose.runtime.LaunchedEffect(ws) {
        vocabulary = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { "${a.repo.words.summary().size} word-list languages; ${ws.payloads.count { !it.text.isNullOrBlank() }} phrases/texts in this draft. Availability varies by the active keyboard's language." }
                .getOrDefault("Could not read local word lists. Check Words and learning.")
        }
    }
    // Availability changes outside MolliKey (a spell checker turned on in Android settings): checked again on return.
    var resumed by remember { mutableIntStateOf(0) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumed++ }
        owner.lifecycle.addObserver(obs); onDispose { owner.lifecycle.removeObserver(obs) }
    }
    var settings by remember { mutableStateOf(a.repo.bridgeSettings ?: BridgeSettings.defaults(providers)) }
    var confirming by remember { mutableStateOf<Pair<Capability, Provider>?>(null) }
    fun choose(c: Capability, p: Provider?) {
        settings = settings.with(c, BridgeSettings.Choice(p != null, p?.info?.id))
        a.repo.bridgeSettings = settings
        a.say(if (p == null) "${capabilityTitle(c)} off." else "${capabilityTitle(c)}: ${p.info.name}.")
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        ScreenHeader("Phone services", "Choices for this phone only: they never go into your keyboards or their exports. Nothing is ever offered or sent in password fields.", onBack = null)
        Info("A dictionary supplies vocabulary; local matching ranks it. Android personal words do not expose another keyboard's private prediction model. Nothing replaces your typing automatically. An app may also supply its own completions, accepted through that app.", "Words and suggestions")
        SectionTitle("Copied text", "Kept in memory only, for an hour at most: never saved, never sent anywhere. Never in password fields, and never anything an app marks as private (such as a copied password).")
        var showCopies by remember { mutableStateOf(a.repo.clipboardChips) }
        androidx.compose.foundation.layout.Row(
            Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(vertical = 4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.ContentPaste, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Text("In the bar", modifier = Modifier.weight(1f).semantics { contentDescription = "Show copied text in the bar, to paste with one tap" })
            androidx.compose.material3.Switch(
                checked = showCopies,
                onCheckedChange = { on ->
                    showCopies = on; a.repo.clipboardChips = on
                    a.say(if (on) "The bar shows what you copy." else "The bar no longer shows what you copy.")
                },
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            )
        }

        for (c in listOf(Capability.COMPLETION, Capability.SPELLING, Capability.NEXT_WORD)) {
            Row(Modifier.padding(top = 12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Icon(capabilityIcon(c), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                SectionTitle(capabilityTitle(c), capabilityExplained(c))
            }
            val offering = providers.filter { c in it.info.capabilities }
            val choice = settings.choices[c]
            val chosen = offering.firstOrNull { choice?.enabled == true && it.info.id == choice.providerId }
            ScopeRow("Off", chosen == null) { choose(c, null) }
            offering.forEach { p ->
                ScopeRow(p.info.name, chosen === p) {
                    if (chosen === p) return@ScopeRow
                    if (p.info.dataUse.staysInMolliKey) choose(c, p) else confirming = c to p
                }
            }
            if (offering.isEmpty()) Text("None yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            chosen?.let { p -> key(resumed) {
                DataUseCard(p, spell)
                if (p.info.id == dev.mollikey.core.bridge.WordEngine.ID) Text(vocabulary, style = MaterialTheme.typography.bodySmall)
                if (p === personal) {
                    var checked by remember { mutableStateOf(personal.status) }
                    var checking by remember { mutableStateOf(false) }
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    Text(checked, style = MaterialTheme.typography.bodySmall)
                    Info("Only chosen capabilities read Android's personal dictionary. Words stay in memory until the keyboard hides, never in exports or learning. Shortcuts are not automatically expanded. Android controls access and language coverage; an empty dictionary is valid.", "Personal words")
                    TextButton(enabled = !checking, modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp), onClick = {
                        checking = true
                        scope.launch {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                personal.suggest(dev.mollikey.core.bridge.SuggestionRequest("", null, java.util.Locale.getDefault().toLanguageTag(), 0, emptySet())) {}
                            }
                            checked = personal.status; checking = false
                        }
                    }) { Text(if (checking) "Checking…" else "Check access for phone language") }
                }
            } }
        }
    }

    confirming?.let { (c, p) ->
        val use = p.info.dataUse
        AlertDialog(onDismissRequest = { confirming = null }, title = { Text("Use ${p.info.name}?") },
            text = { Text("MolliKey will send ${sentWords(use.needs)} to ${use.recipient}. " +
                "Whether it sends that off the phone or keeps it is up to that app, not MolliKey. Never in password fields.") },
            confirmButton = { TextButton(onClick = { confirming = null; choose(c, p) }) { Text("Use it") } },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text("Cancel") } })
    }
}

/** What the chosen provider does with your text, in plain words, and what is needed if it isn't ready. */
@Composable
private fun DataUseCard(p: Provider, spell: AndroidSpellCheckerProvider) {
    val context = LocalContext.current
    val use = p.info.dataUse
    Column(Modifier.padding(start = 8.dp, top = 4.dp, bottom = 8.dp)) {
        // Five facts as symbols; each one spoken in full.
        @Composable
        fun Fact(icon: ImageVector, short: String, full: String) = Row(Modifier.padding(vertical = 2.dp).semantics(mergeDescendants = true) { contentDescription = full },
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Text(short, style = MaterialTheme.typography.bodySmall)
        }
        val inside = !use.leavesMolliKey
        Fact(Icons.Filled.Apps, if (inside) "Inside MolliKey" else "Another app", "Runs: " + if (inside) "inside MolliKey" else "in another app, through Android")
        Fact(Icons.Filled.Person, use.recipient, "Who gets it: " + use.recipient)
        Fact(Icons.AutoMirrored.Filled.Send, sentWords(use.needs), "What it is sent: " + sentWords(use.needs))
        // Short values say the whole fact on their own: a bare "no" next to an icon had to be decoded.
        Fact(if (use.network == Disclosure.NO) Icons.Filled.CloudOff else Icons.Filled.Cloud, when (use.network) {
            Disclosure.NO -> "Stays on the phone"; Disclosure.YES -> "Goes online"; Disclosure.UP_TO_PROVIDER -> "Online? Up to that app"
        }, "May send it off the phone: " + said(use.network))
        Fact(Icons.Filled.History, when (use.keeps) {
            Disclosure.NO -> "Keeps nothing"; Disclosure.YES -> "Keeps or learns from it"; Disclosure.UP_TO_PROVIDER -> "Keeps it? Up to that app"
        }, "Keeps or learns from it: " + said(use.keeps))
        when (val av = p.availability()) {
            Availability.Available -> Fact(Icons.Filled.CheckCircle,
                if (p.info.id == dev.mollikey.core.bridge.WordEngine.ID || p is dev.mollikey.app.bridge.AndroidPersonalWords) "Checked when used" else "Available; results depend on the provider",
                "Availability does not guarantee useful suggestions")
            is Availability.NeedsSetup -> Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Not ready", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Info(av.what + ".", "Not ready")
                if (p.info.kind != ImplementationKind.MOLLIKEY) IconAction(Icons.Filled.Settings, "Open Android's language and input settings") {
                    runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
            is Availability.Unavailable -> Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Icon(Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Not available", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Info(av.why, "Not available")
            }
        }
        if (p === spell) spell.settingsIntent()?.let { intent ->
            CompactIconTextButton(Icons.Filled.Settings, "Its settings", "Open the spell checker's own settings") { runCatching { context.startActivity(intent) } }
        }
        // Xiaomi's Autostart control blocks Android from connecting to another app's service (found on a real phone, D48).
        if (p.info.kind != ImplementationKind.MOLLIKEY && p.availability() != Availability.Available &&
            Build.MANUFACTURER.lowercase() in setOf("xiaomi", "redmi", "poco"))
            Info("On Xiaomi phones the app that provides this may also need Autostart turned on (Settings › Apps › that app).", "Xiaomi")
    }
}

private fun capabilityIcon(c: Capability): ImageVector = when (c) {
    Capability.COMPLETION -> Icons.AutoMirrored.Filled.ShortText
    Capability.SPELLING -> Icons.Filled.Spellcheck
    Capability.NEXT_WORD -> Icons.Filled.FastForward
}

private fun capabilityTitle(c: Capability) = when (c) {
    Capability.COMPLETION -> "Completion"
    Capability.SPELLING -> "Spelling"
    Capability.NEXT_WORD -> "Next word"
}

private fun capabilityExplained(c: Capability) = when (c) {
    Capability.COMPLETION -> "Finishes the word or phrase you are typing."
    Capability.SPELLING -> "Offers another word when one looks misspelt."
    Capability.NEXT_WORD -> "Offers the word that might come next."
}

private fun sentWords(needs: Set<ContextNeed>) = when {
    ContextNeed.PREVIOUS_WORD in needs -> "the word being typed and the one before"
    ContextNeed.CURRENT_WORD in needs -> "the word being typed"
    else -> "nothing you type"
}

private fun said(d: Disclosure) = when (d) {
    Disclosure.NO -> "no"
    Disclosure.YES -> "yes"
    Disclosure.UP_TO_PROVIDER -> "up to that app"
}
