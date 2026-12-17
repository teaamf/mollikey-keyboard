package dev.mollikey.core.validation

import dev.mollikey.core.model.*
import dev.mollikey.core.semantics.EffectSemantics
import dev.mollikey.core.semantics.RefKind
import dev.mollikey.core.resolve.KeyHeightResolver

enum class Severity { ERROR, WARNING, SUGGESTION }

/** One finding. [rule] is the SPEC §7 id; [where] names the object so authors can find it. */
data class Issue(val rule: String, val severity: Severity, val where: String, val message: String) {
    override fun toString() = "$rule ${severity.name.lowercase()} at $where: $message"
}

data class ValidationReport(val issues: List<Issue>) {
    val errors get() = issues.filter { it.severity == Severity.ERROR }
    val isActivatable get() = errors.isEmpty()
    fun rules() = issues.map { it.rule }.toSet()
}

/** Implements SPEC §7. Pure and deterministic: issues are sorted, so output does not depend on map iteration. */
object Validator {
    private val ID = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")
    private val COLOR = Regex("^#([0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")
    /** type/subtype only: MIME types reach file names and platform APIs, so no path characters (SEC-003). */
    val MIME = Regex("^(image|audio)/[a-z0-9][a-z0-9.+-]{0,40}$")

    fun validate(ws: Workspace): ValidationReport = validate(ws, checkAggregateFaces = true)

    /** Verified published source can rebuild faces admitted before the aggregate checks were added. */
    internal fun validatePublishedSource(ws: Workspace): ValidationReport = validate(ws, checkAggregateFaces = false)

    private fun validate(ws: Workspace, checkAggregateFaces: Boolean): ValidationReport {
        val ix = WorkspaceIndex(ws)
        val out = mutableListOf<Issue>()
        fun err(rule: String, where: String, msg: String) = out.add(Issue(rule, Severity.ERROR, where, msg))
        fun warn(rule: String, where: String, msg: String) = out.add(Issue(rule, Severity.WARNING, where, msg))
        fun suggest(rule: String, where: String, msg: String) = out.add(Issue(rule, Severity.SUGGESTION, where, msg))

        idRules(ws, ::err, ::warn)

        // Reference helpers (VAL-002)
        fun ref(where: String, field: String, id: String?, exists: (String) -> Boolean, kind: String) {
            if (id != null && !exists(id)) err("VAL-002", where, "$field refers to missing $kind '$id'")
        }

        for (k in ws.keyboards) {
            val w = "keyboard '${k.id}'"
            if (k.groupIds.isEmpty()) err("VAL-003", w, "A keyboard needs at least one group")
            k.groupIds.groupingBy { it }.eachCount().filter { it.value > 1 }.keys.forEach {
                err("VAL-003", w, "Group '$it' is added more than once; add it once and navigate to it instead")
            }
            k.groupIds.forEach { ref(w, "groupIds", it, ix::isGroupLike, "group") }
            k.toolbarGroupId?.let { ref(w, "toolbarGroupId", it, ix::isGroupLike, "group") }
            k.stateIds.forEach { ref(w, "stateIds", it, ix.states::containsKey, "state") }
            ref(w, "languageProfileId", k.languageProfileId, ix.languageProfiles::containsKey, "language profile")
            ref(w, "feedbackProfileId", k.feedbackProfileId, ix.feedbackProfiles::containsKey, "feedback profile")
            ref(w, "themeId", k.themeId, ix.themes::containsKey, "theme")
            k.styleOverride?.let { styleRules(it, w, ::err) }
            k.interaction?.let { timingRules(it, w, ::err) }
        }

        for (l in ws.layouts) {
            if (l.keyWidthUnit?.let { it !in 1..l.columns } == true)
                err("VAL-012", "layout '${l.id}'", "Ordinary key width must fit this grid")
            if (l.columnScale !in setOf(1, 2, 4) || l.rows !in 1..30 || l.columns < 1 || l.columns.toLong() > 30L * l.columnScale)
                err("VAL-012", "layout '${l.id}'", "Rows must be 1–30; columns must fit 30 units at subdivision 1, 2 or 4")
            if (l.horizontalGap?.let { it !in 0f..64f } == true || l.verticalGap?.let { it !in 0f..64f } == true || l.padding !in 0f..64f)
                err("VAL-012", "layout '${l.id}'", "Gaps and padding must be 0–64 dp")
        }

        for (g in ws.groups) {
            val w = "group '${g.id}'"
            ref(w, "layoutId", g.layoutId, ix.layouts::containsKey, "layout")
            ref(w, "feedbackProfileId", g.feedbackProfileId, ix.feedbackProfiles::containsKey, "feedback profile")
            ref(w, "styleProfileId", g.styleProfileId, ix.styleProfiles::containsKey, "style profile")
            g.styleOverride?.let { styleRules(it, w, ::err) }
            g.interaction?.let { timingRules(it, w, ::err) }
            if (g.placements.isEmpty()) err("VAL-004", w, "A group needs at least one placement")
            if (g.rowAlignments.keys.any { row -> row < 0 || ix.layouts[g.layoutId]?.let { row >= it.rows } == true })
                err("VAL-012", w, "Alignment refers to a row outside this grid")
            g.placements.forEach { placement ->
                ref(w, "placement", placement.buttonId, ix.buttons::containsKey, "button")
                placement.background?.let { styleRules(StyleProperties(background = it), "$w row ${placement.row + 1} column ${placement.column + 1}", ::err) }
            }
        }

        for (v in ws.groupVariants) {
            val w = "group variant '${v.id}'"
            val base = ix.groups[v.baseGroupId]
            if (base == null) {
                if (v.baseGroupId in ix.groupVariants) err("VAL-010", w, "A variant's base must be a group, not another variant")
                else err("VAL-002", w, "baseGroupId refers to missing group '${v.baseGroupId}'")
            } else {
                val placed = base.placements.map { it.buttonId }.toSet()
                for (o in v.overrides) {
                    if (o.buttonId !in placed) err("VAL-010", w, "Override names button '${o.buttonId}', which is not placed in '${base.id}'")
                    ref(w, "replaceWithButtonId", o.replaceWithButtonId, ix.buttons::containsKey, "button")
                    ref(w, "effectId", o.effectId, ix.effects::containsKey, "effect")
                    val hasBinding = o.trigger != null && o.effectId != null
                    stepDistanceRules(o.trigger.takeIf { hasBinding }, o.stepDistanceDp, w, ::err)
                    if (o.replaceWithButtonId == null && !hasBinding) err("VAL-010", w, "Override for '${o.buttonId}' changes nothing")
                    if ((o.trigger == null) != (o.effectId == null)) err("VAL-010", w, "Override for '${o.buttonId}' needs both trigger and effectId")
                }
                if (checkAggregateFaces) {
                    val resolved = ix.resolveGroup(v.id) ?: continue
                    for (p in resolved.group.placements.distinctBy { it.buttonId }) {
                        val button = resolved.derivedButtons[p.buttonId] ?: continue
                        val conflict = holdConflict(button) ?: continue
                        val where = "$w key '${p.buttonId}'"
                        err("VAL-022", where, "$where has both long-press and repeat $conflict")
                    }
                }
            }
        }

        // Placement geometry (VAL-005, VAL-006) on resolved groups
        for (id in ix.groups.keys + ix.groupVariants.keys) {
            val rg = ix.resolveGroup(id) ?: continue
            val layout = ix.layouts[rg.group.layoutId] ?: continue
            val occupied = HashMap<Pair<Int, Int>, String>()
            if (id in ix.groupVariants) continue // geometry identical to base; checked there
            for (p in rg.group.placements) {
                val w = "group '$id' placement of '${p.buttonId}'"
                if (p.rowSpan < 1 || p.columnSpan < 1) { err("VAL-005", w, "Spans must be at least 1"); continue }
                // Long arithmetic: a huge span must not overflow past the bounds check.
                if (p.row < 0 || p.column < 0 || p.row.toLong() + p.rowSpan > layout.rows || p.column.toLong() + p.columnSpan > layout.columns) {
                    err("VAL-005", w, "Outside the ${layout.rows}x${layout.columns} layout '${layout.id}'"); continue
                }
                for (r in p.row until p.row + p.rowSpan) for (c in p.column until p.column + p.columnSpan) {
                    val prev = occupied.put(r to c, p.buttonId)
                    if (prev != null) err("VAL-006", w, "Overlaps '$prev' at row $r, column $c")
                }
            }
        }

        // VAL-023: where a key speaks custom text, the cascade must supply that text (never a silent fallback).
        val missingSpeech = sortedSetOf<String>()
        for (k in ws.keyboards) for (gid in Reachability.forKeyboard(ix, k).groups) {
            val rg = ix.resolveGroup(gid) ?: continue
            for (p in rg.group.placements) {
                val b = ix.button(p.buttonId, rg.derivedButtons) ?: continue
                val f = dev.mollikey.core.resolve.FeedbackResolver.resolve(ix, k, rg.group, b).value
                if (f.speak && f.spokenSource == SpokenFeedbackSource.CUSTOM_TEXT && f.speakText.isNullOrBlank()) missingSpeech += "button '${b.id}' in group '$gid'"
            }
        }
        missingSpeech.forEach { err("VAL-023", it, "Spoken feedback is set to custom text, but no speakText applies here") }

        for (s in ws.states) {
            val w = "state '${s.id}'"
            if (s.values.size < 2) err("VAL-007", w, "A state needs at least two values")
            if (s.values.toSet().size != s.values.size) err("VAL-007", w, "State values must be distinct")
            if (s.initial !in s.values) err("VAL-007", w, "Initial value '${s.initial}' is not one of ${s.values}")
            if (s.resetValue != null && s.resetValue !in s.values) err("VAL-007", w, "Reset value '${s.resetValue}' is not one of ${s.values}")
            if (s.sentenceStartValue != null && s.sentenceStartValue !in s.values) err("VAL-007", w, "Sentence-start value '${s.sentenceStartValue}' is not one of ${s.values}")
        }

        for (b in ws.buttons) buttonRules(b, ix, checkAggregateFaces, ::err, ::warn, ::ref)
        // VAL-031 (D54): a symbol the app doesn't know is drawn as the key's words; without words, it would be blank.
        for (b in ws.buttons) for (p in listOf(b.presentation) + b.stateVariants.map { it.presentation }) {
            val sym = p?.symbol ?: continue
            if (!dev.mollikey.core.model.KeySymbols.isKnown(sym))
                warn("VAL-031", "button '${b.id}'", "Shows a symbol this app doesn't have ('$sym'); its words are shown instead")
        }
        ws.app.interaction?.let { timingRules(it, "the app", ::err) }
        for (pack in ws.packs) {
            if (!dev.mollikey.core.assets.PackPayloads.PACK_ID.matches(pack.id) ||
                pack.payloadDigest?.let { !dev.mollikey.core.assets.PackPayloads.DIGEST.matches(it) } == true)
                err("VAL-012", "installed pack '${pack.id}'", "Invalid pack storage reference")
        }
        // VAL-012 (D65): the app's key spacing, like a layout's gaps.
        ws.app.keySpacingDp?.let { if (it.isNaN() || it !in 0f..64f) err("VAL-012", "the app", "Key spacing must be 0–64 dp") }
        // VAL-032 (D62): a row height people can still press and that fits on a phone.
        val heights = listOf("the app" to ws.app.keyHeightDp) + ws.keyboards.map { "keyboard '${it.id}'" to it.keyHeightDp } +
            ws.groups.map { "group '${it.id}'" to it.keyHeightDp }
        for ((where, h) in heights) if (h != null && (h.isNaN() || h < KeyHeightResolver.MIN_DP || h > KeyHeightResolver.MAX_DP))
            err("VAL-032", where, "Key height must be between ${KeyHeightResolver.MIN_DP.toInt()} and ${KeyHeightResolver.MAX_DP.toInt()} dp")
        // A feedback sound must be audio (VAL-002 missing, VAL-013 wrong type).
        assetRef("the app's feedback", "soundAssetId", ws.app.feedback?.soundAssetId, setOf(AssetType.AUDIO), ix, ::err)
        for (f in ws.feedbackProfiles) assetRef("feedback profile '${f.id}'", "soundAssetId", f.soundAssetId, setOf(AssetType.AUDIO), ix, ::err)
        for (b in ws.buttons) assetRef("button '${b.id}' feedbackOverride", "soundAssetId", b.feedbackOverride?.soundAssetId, setOf(AssetType.AUDIO), ix, ::err)
        for (g in ws.groups) assetRef("group '${g.id}' feedbackOverride", "soundAssetId", g.feedbackOverride?.soundAssetId, setOf(AssetType.AUDIO), ix, ::err)
        // VAL-026: one layer chooses a sound file or the system click, not both.
        val soundLayers = listOfNotNull(ws.app.feedback?.let { "the app's feedback" to it }) +
            ws.feedbackProfiles.map { "feedback profile '${it.id}'" to it } +
            ws.buttons.mapNotNull { b -> b.feedbackOverride?.let { "button '${b.id}' feedbackOverride" to it } } +
            ws.groups.mapNotNull { g -> g.feedbackOverride?.let { "group '${g.id}' feedbackOverride" to it } }
        for ((where, f) in soundLayers) if (f.systemClick == true && f.soundAssetId != null)
            err("VAL-026", where, "Choose either a sound file or the system click, not both")

        for (e in ws.effects) effectRules(e, ix, ::err, ::ref)

        for (a in ws.assets) {
            if (a.path.contains("..") || a.path.startsWith("/") || a.path.contains('\\') || a.path.contains(':'))
                err("VAL-013", "asset '${a.id}'", "Asset path must be a relative path inside the asset store")
            // VAL-028: an owned user file is a MolliKey path with its digest, never an outside location (D40).
            if (a.isUserFile && (!dev.mollikey.core.assets.AssetStore.USER_PATH.matches(a.path) || a.sha256?.matches(Regex("^[0-9a-f]{64}$")) != true))
                err("VAL-028", "asset '${a.id}'", "A user file must be a MolliKey-owned copy (user/…) with its SHA-256 digest")
            if (!MIME.matches(a.mimeType)) err("VAL-013", "asset '${a.id}'", "MIME type '${a.mimeType}' must look like image/png or audio/wav")
            else if ((a.type == AssetType.AUDIO) != a.mimeType.startsWith("audio/")) err("VAL-013", "asset '${a.id}'", "Asset type ${a.type} does not match MIME type '${a.mimeType}'")
        }

        for (p in ws.payloads) {
            val w = "payload '${p.id}'"
            if (p.text.isNullOrEmpty() && p.imageAssetId == null && p.audioAssetId == null) err("VAL-019", w, "A payload needs text, an image or audio")
            assetRef(w, "imageAssetId", p.imageAssetId, setOf(AssetType.IMAGE, AssetType.ICON), ix, ::err)
            assetRef(w, "audioAssetId", p.audioAssetId, setOf(AssetType.AUDIO), ix, ::err)
            ref(w, "deliveryPolicyId", p.deliveryPolicyId, ix.deliveryPolicies::containsKey, "delivery policy")
            val pol = p.deliveryPolicyId?.let { ix.deliveryPolicies[it] }
            if (pol != null) {
                val delivers = (pol.playAudio && p.audioAssetId != null) || (pol.speakText && !p.text.isNullOrEmpty()) ||
                    (pol.commitText && !p.text.isNullOrEmpty()) || (pol.commitImage && p.imageAssetId != null) || (pol.commitAudio && p.audioAssetId != null)
                if (!delivers) err("VAL-019", w, "Delivery policy '${pol.id}' delivers none of this payload's content")
                // VAL-029: a fallback needs words to fall back to, and something that can be refused (D44).
                if (pol.textIfMediaRefused && p.text.isNullOrEmpty()) err("VAL-029", w, "It types words if the app refuses the file, but it has no words")
            }
        }
        for (d in ws.deliveryPolicies) {
            if (!d.playAudio && !d.speakText && !d.commitText && !d.commitImage && !d.commitAudio) err("VAL-019", "delivery policy '${d.id}'", "Policy delivers nothing")
            if (d.textIfMediaRefused && !d.commitImage && !d.commitAudio)
                err("VAL-029", "delivery policy '${d.id}'", "Words instead of a refused file need a picture or recording to send")
            if (d.textIfMediaRefused && d.commitText) err("VAL-029", "delivery policy '${d.id}'", "Its words are typed anyway, so they can't also be the fallback")
        }

        // VAL-030 (D53): a rules language with no rules types letters as they are; rules that repeat a "from" conflict.
        for (lp in ws.languageProfiles.filter { it.inputMethod == InputMethodKind.RULES }) {
            val w = "language profile '${lp.id}'"
            if (lp.rules.none { it.from.isNotEmpty() }) warn("VAL-030", w, "Has no rules yet: letters are typed as they are")
            lp.rules.groupBy { it.from }.filter { (k, v) -> k.isNotEmpty() && v.map { it.to }.distinct().size > 1 }.keys
                .forEach { err("VAL-030", w, "Typing \"$it\" has more than one rule") }
            if (lp.rules.any { it.from.isEmpty() }) err("VAL-030", w, "A rule needs letters to type")
        }

        for (sp in ws.styleProfiles) {
            val w = "style profile '${sp.id}'"
            listOfNotNull(sp.normal, sp.pressed, sp.selected, sp.disabled).forEach { styleRules(it, w, ::err) }
        }
        for (t in ws.themes) {
            val w = "theme '${t.id}'"
            listOf("keyboardStyleId" to t.keyboardStyleId, "groupStyleId" to t.groupStyleId, "buttonStyleId" to t.buttonStyleId,
                "popupStyleId" to t.popupStyleId, "candidateStyleId" to t.candidateStyleId)
                .forEach { (f, id) -> ref(w, f, id, ix.styleProfiles::containsKey, "style profile") }
        }
        for (lp in ws.languageProfiles) {
            lp.writingSystemIds.forEach { ref("language profile '${lp.id}'", "writingSystemIds", it, ix.writingSystems::containsKey, "writing system") }
        }

        ambiguityRules(ix, ::err)
        reachabilityRules(ix, ::err, ::warn)
        duplicateSuggestions(ws, ::suggest)

        return ValidationReport(out.distinct().sortedWith(compareBy({ it.severity }, { it.rule }, { it.where }, { it.message })))
    }

    private fun idRules(ws: Workspace, err: (String, String, String) -> Unit, warn: (String, String, String) -> Unit) {
        val kinds: List<Pair<String, List<Pair<String, String?>>>> = listOf(
            "keyboard" to ws.keyboards.map { it.id to it.name },
            "group" to (ws.groups.map { it.id to it.name } + ws.groupVariants.map { it.id to it.name }),
            "layout" to ws.layouts.map { it.id to null },
            "button" to ws.buttons.map { it.id to it.name },
            "effect" to ws.effects.map { it.id to null },
            "state" to ws.states.map { it.id to null },
            "asset" to ws.assets.map { it.id to null },
            "feedback profile" to ws.feedbackProfiles.map { it.id to null },
            "style profile" to ws.styleProfiles.map { it.id to it.name },
            "theme" to ws.themes.map { it.id to it.name },
            "payload" to ws.payloads.map { it.id to null },
            "delivery policy" to ws.deliveryPolicies.map { it.id to null },
            "language profile" to ws.languageProfiles.map { it.id to null },
            "writing system" to ws.writingSystems.map { it.id to null },
        )
        for ((kind, entries) in kinds) {
            entries.forEach { (id, _) -> if (!ID.matches(id)) err("VAL-001", "$kind '$id'", "Ids use lowercase letters, digits, '.', '_' or '-' (max 64)") }
            entries.map { it.first }.groupingBy { it }.eachCount().filter { it.value > 1 }.keys
                .forEach { err("VAL-001", "$kind '$it'", "Id is used by more than one $kind") }
            entries.mapNotNull { it.second }.groupingBy { it }.eachCount().filter { it.value > 1 }.keys
                .forEach { warn("VAL-021", "$kind named '$it'", "More than one $kind has this name") }
        }
    }

    private fun timingRules(t: InteractionTiming, where: String, err: (String, String, String) -> Unit) {
        fun bad(v: Number?, range: ClosedFloatingPointRange<Double>) = v != null && v.toDouble() !in range
        if (bad(t.longPressMs, 150.0..3000.0) || bad(t.doubleTapMs, 0.0..1000.0) || bad(t.swipeMinDp, 5.0..400.0) ||
            bad(t.touchSlopDp, 1.0..100.0) || bad(t.repeatInitialDelayMs, 100.0..2000.0) || bad(t.repeatIntervalMs, 20.0..1000.0))
            err("VAL-012", where, "Interaction timing out of range")
    }

    private fun styleRules(s: StyleProperties, where: String, err: (String, String, String) -> Unit) {
        listOfNotNull(s.background, s.foreground, s.borderColor).forEach {
            if (!COLOR.matches(it)) err("VAL-012", where, "Color '$it' must be #RRGGBB or #AARRGGBB")
        }
        s.fontSizeSp?.let { if (it < 6f || it > 96f) err("VAL-012", where, "Font size must be 6–96 sp") }
        s.fontWeight?.let { if (it < 100 || it > 900) err("VAL-012", where, "Font weight must be 100–900") }
        listOfNotNull(s.cornerRadiusDp, s.borderWidthDp, s.paddingDp).forEach {
            if (it < 0f || it > 200f) err("VAL-012", where, "Sizes must be 0–200 dp")
        }
    }

    private fun assetRef(where: String, field: String, id: String?, allowed: Set<AssetType>, ix: WorkspaceIndex,
                         err: (String, String, String) -> Unit) {
        if (id == null) return
        val a = ix.assets[id]
        if (a == null) err("VAL-002", where, "$field refers to missing asset '$id'")
        else if (a.type !in allowed) err("VAL-013", where, "$field needs ${allowed.joinToString("/")}, but '$id' is ${a.type}")
    }

    private fun buttonRules(
        b: Button, ix: WorkspaceIndex, checkAggregateFaces: Boolean,
        err: (String, String, String) -> Unit, warn: (String, String, String) -> Unit,
        ref: (String, String, String?, (String) -> Boolean, String) -> Unit,
    ) {
        val w = "button '${b.id}'"
        /**
         * Rules for one presentation (the base, or a state variant's, which replaces the base while it applies).
         * VAL-015: without visible text, the spoken label must be explicit. VAL-024: the renderer shows an icon or an
         * image, never both, so setting both would silently ignore one.
         */
        fun presentation(p: Presentation, at: String) {
            assetRef(at, "iconAssetId", p.iconAssetId, setOf(AssetType.ICON, AssetType.IMAGE), ix, err)
            assetRef(at, "imageAssetId", p.imageAssetId, setOf(AssetType.IMAGE, AssetType.ICON), ix, err)
            if (p.iconAssetId != null && p.imageAssetId != null) err("VAL-024", at, "A key shows an icon or an image, not both")
            if (p.text.isNullOrBlank() && (p.iconAssetId != null || p.imageAssetId != null) && p.contentDescription.isNullOrBlank())
                err("VAL-015", at, "A key without visible text needs a spoken description for screen readers")
        }
        presentation(b.presentation, w)
        val p = b.presentation
        if (p.text.isNullOrEmpty() && p.iconAssetId == null && p.imageAssetId == null && p.symbol == null) warn("VAL-014", w, "Button shows nothing")
        if (b.bindings.isEmpty() && b.stateVariants.all { it.bindings.isNullOrEmpty() }) warn("VAL-016", w, "Button does nothing when pressed")
        fun bindings(list: List<Binding>, at: String) {
            list.groupingBy { it.trigger }.eachCount().filter { it.value > 1 }.keys.forEach { err("VAL-009", at, "Trigger $it is bound more than once") }
            for (binding in list) {
                ref(at, "binding ${binding.trigger}", binding.effectId, ix.effects::containsKey, "effect")
                stepDistanceRules(binding.trigger, binding.stepDistanceDp, at, err)
            }
        }
        bindings(b.bindings, w)
        b.interaction?.let { timingRules(it, w, err) }
        // VAL-022: LONG_PRESS and REPEAT both act on a held key, so one face may bind only one of them.
        if (holdConflict(b) != null)
            err("VAL-022", w, "A key cannot use both long-press and repeat; both act while the key is held")
        ref(w, "feedbackProfileId", b.feedbackProfileId, ix.feedbackProfiles::containsKey, "feedback profile")
        ref(w, "styleProfileId", b.styleProfileId, ix.styleProfiles::containsKey, "style profile")
        b.styleOverride?.let { styleRules(it, w, err) }
        b.stateVariants.forEach { v ->
            val at = "$w when ${describe(v)}"
            for (c in v.conditions) {
                val st = ix.states[c.stateId]
                if (st == null) err("VAL-002", at, "Condition refers to missing state '${c.stateId}'")
                else if (c.value !in st.values) err("VAL-008", at, "'${c.value}' is not a value of state '${st.id}'")
            }
            if (v.conditions.groupBy { it.stateId }.any { it.value.size > 1 }) err("VAL-008", at, "A variant names the same state twice")
            // What the key shows while this variant applies: the base with the variant's fields on top (D35).
            v.presentation?.let { presentation(b.presentation.overriddenBy(it), at) }
            v.bindings?.let { bindings(it, at) }
            v.styleOverride?.let { styleRules(it, at, err) }
        }
        // Each new aggregate rule needs only one co-applicable witness per key.
        var reportedSymbol = false
        var reportedPictures = false
        var reportedHold = false
        // VAL-025: variants that can apply together must not disagree, so the result never depends on their order.
        for ((i, a) in b.stateVariants.withIndex()) for (c in b.stateVariants.drop(i + 1)) {
            if (!a.overlaps(c)) continue
            val clashes = mutableListOf<String>()
            val pa = a.presentation; val pc = c.presentation
            if (pa != null && pc != null) {
                if (pa.text != null && pc.text != null && pa.text != pc.text) clashes += "text"
                if (pa.iconAssetId != null && pc.iconAssetId != null && pa.iconAssetId != pc.iconAssetId) clashes += "icon"
                if (pa.imageAssetId != null && pc.imageAssetId != null && pa.imageAssetId != pc.imageAssetId) clashes += "image"
                if (pa.contentDescription != null && pc.contentDescription != null && pa.contentDescription != pc.contentDescription) clashes += "description"
                if (checkAggregateFaces && !reportedSymbol && pa.symbol != null && pc.symbol != null && pa.symbol != pc.symbol) {
                    val pair = "when ${describe(a)} and when ${describe(c)}"
                    err("VAL-025", w, "$w sets different symbols in two variants that can apply together ($pair)")
                    reportedSymbol = true
                }
                if (checkAggregateFaces && !reportedPictures &&
                    ((pa.iconAssetId != null && pc.imageAssetId != null) || (pc.iconAssetId != null && pa.imageAssetId != null))) {
                    val pair = "when ${describe(a)} and when ${describe(c)}"
                    err("VAL-024", w, "$w shows both an icon and an image in two variants that can apply together ($pair)")
                    reportedPictures = true
                }
            }
            val ba = a.bindings.orEmpty().associateBy { it.trigger }
            val bc = c.bindings.orEmpty()
            bc.forEach { binding -> ba[binding.trigger]?.let { first ->
                if (first.effectId != binding.effectId) clashes += "${binding.trigger.name.lowercase()} action"
                if (first.stepDistanceDp != null && binding.stepDistanceDp != null && first.stepDistanceDp != binding.stepDistanceDp)
                    clashes += "${binding.trigger.name.lowercase()} step distance"
            } }
            if (checkAggregateFaces && !reportedHold &&
                ((Trigger.LONG_PRESS in ba && bc.any { it.trigger == Trigger.REPEAT }) ||
                    (Trigger.REPEAT in ba && bc.any { it.trigger == Trigger.LONG_PRESS }))) {
                val pair = "when ${describe(a)} and when ${describe(c)}"
                err("VAL-022", w, "$w has long-press and repeat in two variants that can apply together ($pair)")
                reportedHold = true
            }
            if (a.styleOverride != null && c.styleOverride != null) {
                // Direct model callers can still compile legacy source, but must not validate a schema-2 combination
                // that its legacy decoder would subsequently discard. New source can combine disjoint assignments.
                if (ix.ws.schemaVersion < Workspace.SPARSE_VARIANT_STYLE_SCHEMA) {
                    if (a.styleOverride != c.styleOverride) clashes += "style"
                } else clashes += conflictingStyleProperties(a.styleOverride, c.styleOverride)
            }
            if (clashes.isNotEmpty()) err("VAL-025", w, "Variants 'when ${describe(a)}' and 'when ${describe(c)}' can apply together " +
                "and both change ${clashes.joinToString(", ")} differently; add a condition so they can't both apply")
        }
    }

    private fun stepDistanceRules(trigger: Trigger?, distance: Float?, where: String, err: (String, String, String) -> Unit) {
        if (distance == null) return
        if (trigger?.stepDirection == null) err("VAL-033", where, "Only a stepped drag can set a step distance")
        else if (distance !in Binding.STEP_DISTANCE_RANGE)
            err("VAL-033", where, "A drag step must be between 1 and 400 dp")
    }

    /** A base binding survives every state row, so checking one row at a time covers base-plus-row conflicts. */
    private fun holdConflict(button: Button): String? {
        val base = button.bindings.map { it.trigger }.toSet()
        fun conflicts(triggers: Set<Trigger>) = Trigger.LONG_PRESS in triggers && Trigger.REPEAT in triggers
        if (conflicts(base)) return "in its base bindings"
        return button.stateVariants.firstOrNull { conflicts(base + it.bindings.orEmpty().map { b -> b.trigger }) }
            ?.let { "when ${describe(it)}" }
    }

    private fun conflictingStyleProperties(a: StyleProperties, b: StyleProperties): List<String> = buildList {
        fun <T> check(property: String, x: T?, y: T?) { if (x != null && y != null && x != y) add("style $property") }
        check("background", a.background, b.background); check("foreground", a.foreground, b.foreground)
        check("font size", a.fontSizeSp, b.fontSizeSp); check("font weight", a.fontWeight, b.fontWeight)
        check("corner radius", a.cornerRadiusDp, b.cornerRadiusDp); check("border width", a.borderWidthDp, b.borderWidthDp)
        check("border colour", a.borderColor, b.borderColor); check("padding", a.paddingDp, b.paddingDp)
    }

    private fun describe(v: StateVariant) = v.conditions.joinToString(" and ") { "${it.stateId}=${it.value}" }

    private fun effectRules(e: Effect, ix: WorkspaceIndex, err: (String, String, String) -> Unit,
                            ref: (String, String, String?, (String) -> Boolean, String) -> Unit) {
        val w = "effect '${e.id}'"
        // What an Effect refers to and what it must satisfy come from its semantics entry (D29).
        for (r in EffectSemantics.references(e)) {
            val exists = when (r.kind) {
                RefKind.STATE -> ix.states.containsKey(r.id)
                RefKind.GROUP -> ix.isGroupLike(r.id)
                RefKind.KEYBOARD -> ix.keyboards.containsKey(r.id)
                RefKind.LANGUAGE_PROFILE -> ix.languageProfiles.containsKey(r.id)
                RefKind.ASSET -> ix.assets.containsKey(r.id)
                RefKind.PAYLOAD -> ix.payloads.containsKey(r.id)
            }
            ref(w, r.field, r.id, { exists }, r.kind.noun)
        }
        EffectSemantics.problems(e, ix).forEach { err(it.rule, w, it.message) }
    }

    /** VAL-011: different buttons, same visible content, different TAP behavior, same group. */
    private fun ambiguityRules(ix: WorkspaceIndex, err: (String, String, String) -> Unit) {
        for (id in ix.groups.keys + ix.groupVariants.keys) {
            val rg = ix.resolveGroup(id) ?: continue
            val seen = HashMap<Triple<String?, String?, String?>, Pair<String, String>>()
            for (bid in rg.group.placements.map { it.buttonId }.distinct()) {
                val b = ix.button(bid, rg.derivedButtons) ?: continue
                val p = b.presentation
                if (p.text.isNullOrEmpty() && p.iconAssetId == null && p.imageAssetId == null) continue
                val key = Triple(p.text, p.iconAssetId, p.imageAssetId)
                val tap = b.bindings.firstOrNull { it.trigger == Trigger.TAP }?.effectId?.let { ix.effects[it] }
                val tapSig = tap?.let { Codec.canonical.encodeToString(Effect.serializer(), it).replace(Regex("\"id\":\"[^\"]*\",?"), "") } ?: "none"
                val prev = seen[key]
                if (prev != null && prev.second != tapSig) {
                    err("VAL-011", "group '$id'", "Buttons '${prev.first}' and '$bid' look identical but do different things")
                } else if (prev == null) seen[key] = bid to tapSig
            }
        }
    }

    private fun reachabilityRules(ix: WorkspaceIndex, err: (String, String, String) -> Unit, warn: (String, String, String) -> Unit) {
        val reach = Reachability.compute(ix)
        for (k in ix.ws.keyboards) {
            val r = Reachability.forKeyboard(ix, k)
            // VAL-008: states used by reachable buttons/effects must be declared on the keyboard
            for (sid in r.states) if (sid !in k.stateIds && sid in ix.states)
                err("VAL-008", "keyboard '${k.id}'", "Uses state '$sid' but does not declare it in stateIds")
            // VAL-020
            val methods = (r.languageProfiles + listOfNotNull(k.languageProfileId)).mapNotNull { ix.languageProfiles[it]?.inputMethod }
            if (methods.any { it != InputMethodKind.DIRECT } && r.effects.none { ix.effects[it] is Effect.SendInputToken })
                err("VAL-020", "keyboard '${k.id}'", "Uses a composing input method but no button sends input tokens")
            // VAL-027: a composing method that understands none of the keyboard's tokens can't compose anything; one
            // that understands only some types the rest as-is (fine for a digit, worth knowing for letters).
            val tokens = r.effects.mapNotNull { (ix.effects[it] as? Effect.SendInputToken)?.token }.distinct().sorted()
            if (tokens.isNotEmpty()) for (m in methods.distinct().filter { it != InputMethodKind.DIRECT }) {
                val foreign = tokens.filterNot { dev.mollikey.core.language.InputMethodEngine.understands(m, it) }
                val name = dev.mollikey.core.language.InputMethodEngine.displayName(m)
                val kb = k.name ?: k.id
                if (foreign.size == tokens.size)
                    err("VAL-027", "keyboard '${k.id}'", "Keyboard '$kb': the $name input method understands none of its input tokens (${foreign.take(6).joinToString(", ")}…); they would be typed as-is")
                else if (foreign.isNotEmpty())
                    warn("VAL-027", "keyboard '${k.id}'", "Keyboard '$kb': the $name input method types these input tokens as-is: ${foreign.take(6).joinToString(", ")}")
            }
        }
        fun unused(kind: String, ids: Collection<String>, used: Set<String>) =
            ids.filter { it !in used }.forEach { warn("VAL-017", "$kind '$it'", "Not used by any keyboard") }
        unused("group", ix.groups.keys + ix.groupVariants.keys, reach.groups)
        unused("button", ix.buttons.keys, reach.buttons)
        unused("effect", ix.effects.keys, reach.effects)
        unused("layout", ix.layouts.keys, reach.layouts)
        unused("state", ix.states.keys, reach.states)
    }

    private fun duplicateSuggestions(ws: Workspace, suggest: (String, String, String) -> Unit) {
        fun <T> dup(kind: String, items: List<T>, id: (T) -> String, strip: (T) -> T, enc: (T) -> String) {
            items.groupBy { enc(strip(it)) }.values.filter { it.size > 1 }.forEach { same ->
                val ids = same.map(id).sorted()
                suggest("VAL-018", "$kind '${ids.first()}'", "Identical to ${ids.drop(1).joinToString { "'$it'" }}; consider reusing one")
            }
        }
        val j = Codec.canonical
        dup("button", ws.buttons, { it.id }, { it.copy(id = "", name = null) }, { j.encodeToString(Button.serializer(), it) })
        dup("layout", ws.layouts, { it.id }, { it.copy(id = "") }, { j.encodeToString(Layout.serializer(), it) })
        dup("group", ws.groups, { it.id }, { it.copy(id = "", name = null) }, { j.encodeToString(Group.serializer(), it) })
    }
}

/** What a keyboard (or the whole workspace) can reach. Used for VAL-008/017/020 and where-used. */
data class Reach(
    val groups: Set<String>, val buttons: Set<String>, val effects: Set<String>, val layouts: Set<String>,
    val states: Set<String>, val languageProfiles: Set<String>,
)

object Reachability {
    fun compute(ix: WorkspaceIndex): Reach {
        val all = ix.ws.keyboards.map { forKeyboard(ix, it) }
        return Reach(
            all.flatMap { it.groups }.toSet() + ix.ws.groupVariants.filter { v -> all.any { v.id in it.groups } }.map { it.baseGroupId },
            all.flatMap { it.buttons }.toSet(), all.flatMap { it.effects }.toSet(),
            all.flatMap { it.layouts }.toSet(), all.flatMap { it.states }.toSet(), all.flatMap { it.languageProfiles }.toSet(),
        )
    }

    fun forKeyboard(ix: WorkspaceIndex, k: Keyboard): Reach {
        val groups = LinkedHashSet<String>(); val buttons = HashSet<String>(); val effects = HashSet<String>()
        val layouts = HashSet<String>(); val states = HashSet<String>(); val langs = HashSet<String>()
        val queue = ArrayDeque(k.groupIds + listOfNotNull(k.toolbarGroupId))
        while (queue.isNotEmpty()) {
            val gid = queue.removeFirst()
            if (!groups.add(gid)) continue
            val rg = ix.resolveGroup(gid) ?: continue
            layouts += rg.group.layoutId
            ix.groupVariants[gid]?.let { v ->
                groups += v.baseGroupId
                v.overrides.forEach { o -> o.replaceWithButtonId?.let { buttons += it }; o.effectId?.let { effects += it } }
            }
            for (p in rg.group.placements) {
                val b = ix.button(p.buttonId, rg.derivedButtons) ?: continue
                buttons += p.buttonId.substringBefore('@')
                val bs = b.bindings + b.stateVariants.flatMap { it.bindings.orEmpty() }
                b.stateVariants.forEach { v -> v.conditions.forEach { states += it.stateId } }
                for (bd in bs) {
                    effects += bd.effectId
                    val e = ix.effects[bd.effectId] ?: continue
                    for (r in EffectSemantics.references(e)) when (r.kind) {
                        RefKind.GROUP -> queue += r.id
                        RefKind.STATE -> states += r.id
                        RefKind.LANGUAGE_PROFILE -> langs += r.id
                        RefKind.KEYBOARD, RefKind.ASSET, RefKind.PAYLOAD -> Unit
                    }
                }
            }
        }
        return Reach(groups, buttons, effects, layouts, states, langs)
    }
}
