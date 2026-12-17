package dev.mollikey.core.config

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.CompiledBundle
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.edit.AppSettingsEditing
import dev.mollikey.core.edit.Editing
import dev.mollikey.core.edit.ButtonEditing
import dev.mollikey.core.edit.StateEditing
import dev.mollikey.core.edit.StyleEditing
import dev.mollikey.core.edit.StyleLook
import dev.mollikey.core.edit.StyleUsage
import dev.mollikey.core.edit.StyleUser
import dev.mollikey.core.edit.ThemeSlot
import dev.mollikey.core.edit.FeedbackEditing
import dev.mollikey.core.edit.FeedbackUsage
import dev.mollikey.core.edit.FeedbackUser
import dev.mollikey.core.edit.LanguageEditing
import dev.mollikey.core.edit.LanguageUsage
import dev.mollikey.core.edit.AssetEditing
import dev.mollikey.core.edit.AssetUsage
import dev.mollikey.core.edit.AuthoringEditing
import dev.mollikey.core.edit.TimingTarget
import dev.mollikey.core.assets.AssetIngest
import dev.mollikey.core.assets.AssetStore
import dev.mollikey.core.assets.DirectoryAssetStore
import dev.mollikey.core.assets.KeyboardArchive
import dev.mollikey.core.model.AssetType
import java.io.File
import dev.mollikey.core.model.InputMethodKind
import dev.mollikey.core.model.TextDirection
import dev.mollikey.core.model.StateCondition
import dev.mollikey.core.model.StateLifetime
import dev.mollikey.core.model.StateVariant
import dev.mollikey.core.edit.GroupEditing
import dev.mollikey.core.edit.GroupVariantEditing
import dev.mollikey.core.model.FeedbackProfile
import dev.mollikey.core.model.StyleProperties
import dev.mollikey.core.edit.KeyboardEditing
import dev.mollikey.core.edit.KeyboardPackages
import dev.mollikey.core.edit.Refusal
import dev.mollikey.core.model.ObjectRef
import dev.mollikey.core.model.Placement
import dev.mollikey.core.model.Kind
import dev.mollikey.core.edit.Usage
import dev.mollikey.core.model.Codec
import dev.mollikey.core.model.Effect
import dev.mollikey.core.model.Trigger
import dev.mollikey.core.model.Workspace
import dev.mollikey.core.validation.Validator
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** How many earlier drafts undo keeps (about 130 KB each for the built-in keyboards). */
private const val MAX_UNDO = 50
private const val DRAFT_READ_FAILURE = "Could not read the saved draft. Check storage and try again."

/**
 * On-device implementation: a generation store for activation plus a draft file. All state changes go through the
 * synchronized methods below, so drafts and activations have exactly one writer.
 */
class LocalConfigurationService(
    private val store: GenerationStore,
    /** MolliKey-owned user files (D40); by default beside the configuration, where the app reads them. */
    private val assetStore: AssetStore = DirectoryAssetStore(File(store.rootDir, "assets")),
    /** The platform's full decode check for images (a valid header over garbage must not pass); null in pure tests. */
    private val decodes: ((AssetIngest.Kind, ByteArray) -> Boolean)? = null,
    /** The platform's reading of a sound's length in milliseconds (null: unreadable); sounds over a minute are refused. */
    private val soundLength: ((ByteArray) -> Long?)? = null,
    private val packPayloadStore: dev.mollikey.core.assets.PackPayloadStore? = null,
    private val builtIn: () -> Workspace,
) : ConfigurationService {
    private val listeners = CopyOnWriteArrayList<(ActiveConfiguration) -> Unit>()
    private val draftListeners = CopyOnWriteArrayList<() -> Unit>()
    private val builtInWorkspace: Workspace by lazy { builtIn() }
    private val builtInCompiled: CompileResult.Ok by lazy { Compiler.compile(builtInWorkspace) as CompileResult.Ok }
    private val builtInBundle: CompiledBundle get() = builtInCompiled.bundle
    private val builtInJson: String by lazy { Codec.encode(builtInWorkspace) }
    private val activeLock = Any()
    private val draftLock = Any()
    private val draftFileLock = Any()

    /** Cached active configuration, keyed by the ACTIVE pointer it was loaded for (fallbacks included). */
    private var cached: Pair<Int?, ActiveConfiguration>? = null

    override fun active(): ActiveConfiguration {
        var activated: ActiveConfiguration? = null
        val result = synchronized(activeLock) {
            val requested = try {
                store.readActiveGeneration()
            } catch (_: IOException) {
                // Keep the verified live snapshot, or recover a confirmed publication if this is a cold start.
                return@synchronized cached?.second?.takeIf { it.generation != null }
                    ?.copy(source = ActiveConfiguration.Source.FALLBACK, activePointerUnreadable = true)
                    ?: store.loadPublishedRecovery(::recompileGeneration)?.let {
                        ActiveConfiguration(it.bundle, it.generation, ActiveConfiguration.Source.FALLBACK, activePointerUnreadable = true)
                            .also { recovered -> cached = null to recovered }
                    }
                    ?: ActiveConfiguration(builtInBundle, null, ActiveConfiguration.Source.BUILT_IN, activePointerUnreadable = true)
            }
            cached?.let { (key, value) -> if (key == requested && !value.activePointerUnreadable) return@synchronized value }
            val loaded = store.loadActive(requested, recompile = ::recompileGeneration)
            if (loaded != null && !loaded.fellBack) {
                refreshPublishedStockShift(loaded.generation) { activated = it }?.let { return@synchronized it }
            }
            val value = when {
                loaded == null -> ActiveConfiguration(builtInBundle, null, ActiveConfiguration.Source.BUILT_IN)
                loaded.fellBack -> ActiveConfiguration(loaded.bundle, loaded.generation, ActiveConfiguration.Source.FALLBACK)
                else -> ActiveConfiguration(loaded.bundle, loaded.generation, ActiveConfiguration.Source.ACTIVE)
            }
            cached = requested to value
            value
        }
        activated?.let(::notifyActiveListeners)
        return result
    }

    private fun recompileGeneration(source: String): CompileResult.Ok? =
        (Codec.decode(source) as? Codec.Result.Ok)?.let { Compiler.recompilePublished(it.workspace) as? CompileResult.Ok }

    /**
     * Upgrade the verified active source by publishing a new exact source/bundle pair. The draft may contain
     * unfinished edits, so the IME startup path never reads or publishes it here.
     */
    private fun refreshPublishedStockShift(generation: Int, onActivated: (ActiveConfiguration) -> Unit): ActiveConfiguration? {
        val source = store.sourceOf(generation) ?: return null
        val workspace = (Codec.decode(source) as? Codec.Result.Ok)?.workspace ?: return null
        val updated = dev.mollikey.core.templates.LatinShift.upgradePublished(workspace)
        if (updated == workspace) return null
        val json = Codec.encodeReadableDraft(updated) ?: return null
        if (runCatching { store.readActiveGeneration() }.getOrNull() != generation) return null
        return if (activateSourceLocked(json, onActivated = onActivated) is ActivateResult.Activated) cached?.second else null
    }

    override fun draftJson(): String = synchronized(draftFileLock) { store.loadDraft() ?: builtInJson }

    override fun draft(): DraftState = withDraftLock { markDraft ->
        val source = try { synchronized(draftFileLock) { store.loadDraft() } } catch (_: IOException) { return@withDraftLock unreadableDraft() }
        val effective = source ?: builtInJson
        val s = stateOf(effective)
        val compiled = memo?.takeIf { it.json == effective }?.compiled
        // A saved draft upgraded on loading is saved upgraded, once, so the change (and its note) happens once (D42).
        if (s.bundle != null && s.notes.isNotEmpty() && s.workspace != null && source != null) {
            val upgraded = Codec.encodeReadableDraft(s.workspace)
            if (upgraded != null && runCatching { saveDraft(upgraded, undoable = false, onDraftChanged = markDraft) }.isSuccess) {
                if (compiled != null) memo = Memo(upgraded, s.workspace, compiled, emptyList())
                return@withDraftLock s.copy(sourceDigest = Compiler.sha256(upgraded))
            }
        }
        s
    }

    override fun inspectDraft(): DraftState = synchronized(draftLock) {
        try { stateOf(draftJson()) } catch (_: IOException) { unreadableDraft() }
    }

    override fun draftPublication(draft: DraftState): DraftPublication = synchronized(draftLock) {
        val source = try { draftJson() } catch (_: IOException) {
            return if (draft.sourceDigest == null) DraftPublication.REPAIR else DraftPublication.SUPERSEDED
        }
        return publicationOf(draft, source)
    }

    private fun publicationOf(draft: DraftState, source: String): DraftPublication {
        if (draft.sourceDigest != Compiler.sha256(source)) return DraftPublication.SUPERSEDED
        if (draft.bundle == null) return DraftPublication.REPAIR
        val decoded = Codec.decode(source) as? Codec.Result.Ok ?: return DraftPublication.SAVE_REQUIRED
        // The editor derives this index for hand-edited JSON. All authored fields must match the saved source.
        val workspace = draft.workspace ?: return DraftPublication.SAVE_REQUIRED
        if (decoded.workspace.copy(editedBuiltIns = workspace.editedBuiltIns) != workspace) return DraftPublication.SAVE_REQUIRED
        val compiledBundle = ((memo?.takeIf { it.json == source && it.workspace == decoded.workspace }?.compiled
            ?: compileSource(source, decoded.workspace)) as? CompileResult.Ok)?.bundle
        if (compiledBundle != draft.bundle) return DraftPublication.SAVE_REQUIRED
        val current = active()
        val published = if (current.generation == null) builtInJson else store.sourceOf(current.generation)
        return if (source == published && current.bundle == compiledBundle) DraftPublication.ON else DraftPublication.READY
    }

    override fun check(json: String): CheckResult = when (val d = Codec.decode(json)) {
        is Codec.Result.Failure -> CheckResult.Unreadable(d.message)
        is Codec.Result.Ok -> CheckResult.Checked(Validator.validate(d.workspace))
    }

    override fun usage(buttonId: String): Usage? = draftWorkspace()?.let { Editing.usage(it, buttonId) }

    override fun explain(keyboardId: String, groupId: String, buttonId: String, position: Pair<Int, Int>?): Map<String, String> =
        draftWorkspace()?.let { Compiler.explain(it, keyboardId, groupId, buttonId, position = position) }.orEmpty()

    override fun saveDraftJson(json: String): CheckResult = withDraftLock { markDraft -> saveDraftJsonLocked(json, markDraft) }

    private fun saveDraftJsonLocked(json: String, onDraftChanged: () -> Unit): CheckResult {
        if (json.toByteArray(Charsets.UTF_8).size > ConfigurationService.MAX_CONFIG_BYTES)
            return CheckResult.Unreadable("Configuration is larger than ${ConfigurationService.MAX_CONFIG_BYTES / 1024} KB")
        return try {
            saveDraft(json, onDraftChanged = onDraftChanged)
            val checked = check(json)
            if (checked is CheckResult.Unreadable) checked.copy(persisted = true) else checked
        } catch (_: IOException) {
            CheckResult.SaveFailed
        }
    }

    override fun edit(change: (Workspace) -> Workspace): EditResult = editWith { change(it) to null }

    override fun setLabel(buttonId: String, text: String?, description: String?) =
        edit { Editing.setLabel(it, buttonId, text, description) }

    override fun setStyle(buttonId: String, background: String?, foreground: String?) =
        edit { Editing.setStyle(it, buttonId, background, foreground) }

    override fun setInteractionBinding(buttonId: String, trigger: Trigger, effect: Effect?, stepDistanceDp: Float?) =
        edit { Editing.setInteractionBinding(it, buttonId, trigger, effect, stepDistanceDp) }

    override fun removeInteractionBinding(buttonId: String, trigger: Trigger) = setInteractionBinding(buttonId, trigger, null)

    override fun exportKeyboard(keyboardId: String): ExportResult {
        val ws = draftWorkspace() ?: return ExportResult.Unavailable("The draft can't be read; fix it in the JSON editor first")
        val p = KeyboardPackages.export(ws, keyboardId) ?: return ExportResult.Unavailable("No keyboard '$keyboardId' in the draft")
        return ExportResult.Exported(KeyboardPackages.encode(p), keyboardId, p.notes)
    }

    override fun importKeyboard(packageJson: String): ImportResult = withDraftLock { markDraft -> importKeyboardLocked(packageJson, markDraft) }

    private fun importKeyboardLocked(packageJson: String, onDraftChanged: () -> Unit): ImportResult {
        val (p, unreadable) = KeyboardPackages.decode(packageJson)
        if (p == null) return ImportResult.Rejected(listOf(unreadable ?: "Unreadable package"))
        KeyboardPackages.check(p).takeIf { it.isNotEmpty() }?.let { return ImportResult.Rejected(it) }
        val ws = draftWorkspace() ?: return ImportResult.Unavailable("The draft can't be read; fix it in the JSON editor first")
        val merged = KeyboardPackages.merge(ws, p)
        return when (val c = Compiler.compile(merged.workspace)) {
            is CompileResult.Rejected -> ImportResult.Rejected(listOf("The keyboard doesn't fit into this configuration"), c.report)
            is CompileResult.Ok -> try {
                val json = Codec.encode(merged.workspace)
                saveDraft(json, onDraftChanged = onDraftChanged)
                ImportResult.Imported(merged.keyboardId, merged.renamed.size, merged.reused.size, merged.added,
                    DraftState(merged.workspace, c.bundle, c.report, sourceDigest = Compiler.sha256(json)))
            } catch (_: IOException) {
                ImportResult.Unavailable("Could not save this keyboard. Try importing the file again.")
            }
        }
    }

    override fun createKeyboard(name: String, startGroupId: String, declareNeededStates: Boolean) =
        editWith { KeyboardEditing.create(it, name, startGroupId, declareNeededStates) }
    override fun renameKeyboard(keyboardId: String, name: String) = edit { KeyboardEditing.rename(it, keyboardId, name) }
    override fun addGroupToKeyboard(keyboardId: String, groupId: String, declareNeededStates: Boolean) =
        edit { KeyboardEditing.addGroup(it, keyboardId, groupId, declareNeededStates) }
    override fun removeGroupFromKeyboard(keyboardId: String, groupId: String, newStartGroupId: String?) =
        edit { KeyboardEditing.removeGroup(it, keyboardId, groupId, newStartGroupId) }
    override fun setInitialGroup(keyboardId: String, groupId: String) = edit { KeyboardEditing.setInitialGroup(it, keyboardId, groupId) }
    override fun addStateToKeyboard(keyboardId: String, stateId: String) = edit { KeyboardEditing.addState(it, keyboardId, stateId) }
    override fun removeStateFromKeyboard(keyboardId: String, stateId: String) = edit { KeyboardEditing.removeState(it, keyboardId, stateId) }
    override fun setLanguageProfile(keyboardId: String, languageProfileId: String?) = edit { KeyboardEditing.setLanguageProfile(it, keyboardId, languageProfileId) }
    override fun setFeedbackProfile(keyboardId: String, feedbackProfileId: String?) = edit { KeyboardEditing.setFeedbackProfile(it, keyboardId, feedbackProfileId) }
    override fun setTheme(keyboardId: String, themeId: String?) = edit { KeyboardEditing.setTheme(it, keyboardId, themeId) }
    override fun setKeyboardBarSteady(keyboardId: String, steady: Boolean) = edit { KeyboardEditing.setBarSteady(it, keyboardId, steady) }

    override fun createGroup(name: String, layoutId: String, firstButtonId: String) = editWith { GroupEditing.createGroup(it, name, layoutId, firstButtonId) }
    override fun renameGroup(groupId: String, name: String) = edit { GroupEditing.renameGroup(it, groupId, name) }
    override fun setGroupLayout(groupId: String, layoutId: String) = edit { GroupEditing.setGroupLayout(it, groupId, layoutId) }
    override fun createLayout(rows: Int, columns: Int) = editWith { GroupEditing.createLayout(it, rows, columns) }
    override fun copyLayoutForGroup(groupId: String) = editWith { GroupEditing.copyLayoutForGroup(it, groupId) }
    override fun resizeLayout(layoutId: String, rows: Int, columns: Int) = edit { GroupEditing.resizeLayout(it, layoutId, rows, columns) }
    override fun setRowAlignment(groupId: String, rows: Set<Int>, alignment: dev.mollikey.core.model.RowAlignment?) =
        edit { dev.mollikey.core.edit.RowAlignmentEditing.set(it, groupId, rows, alignment) }
    override fun addPlacement(groupId: String, buttonId: String, row: Int, column: Int, rowSpan: Int, columnSpan: Int?) =
        arrange(groupId) { w ->
            val next = GroupEditing.addPlacement(w, groupId, buttonId, row, column, rowSpan, columnSpan)
            GroupEditing.Arrangement(next, next.groups.first { it.id == groupId }.placements.single { it.row == row && it.column == column })
        }
    override fun removePlacement(groupId: String, row: Int, column: Int) = edit { GroupEditing.removePlacement(it, groupId, row, column) }
    override fun movePlacement(groupId: String, row: Int, column: Int, toRow: Int, toColumn: Int) =
        arrange(groupId) { GroupEditing.moveWithLocation(it, groupId, row, column, toRow, toColumn) }
    override fun resizePlacement(groupId: String, row: Int, column: Int, rowSpan: Int, columnSpan: Int) =
        arrange(groupId) { GroupEditing.resizeWithLocation(it, groupId, row, column, rowSpan, columnSpan) }
    override fun resizePlacementHalfColumns(groupId: String, row: Int, column: Int, rowSpan: Int, halfColumns: Int) =
        arrange(groupId) { dev.mollikey.core.edit.KeyWidthEditing.resize(it, groupId, row, column, rowSpan, halfColumns) }
    override fun useKeyWidthAsUnit(groupId: String, row: Int, column: Int) =
        edit { dev.mollikey.core.edit.KeyWidthEditing.useAsUnit(it, groupId, row, column) }
    override fun resetGridKeyWidthUnit(layoutId: String) =
        edit { dev.mollikey.core.edit.KeyWidthEditing.resetUnit(it, layoutId) }
    override fun swapPlacements(groupId: String, row: Int, column: Int, otherRow: Int, otherColumn: Int) =
        arrange(groupId) { w ->
            val next = GroupEditing.swapPlacements(w, groupId, row, column, otherRow, otherColumn)
            val at = next.groups.first { it.id == groupId }.placements.first {
                otherRow in it.row until it.row + it.rowSpan && otherColumn in it.column until it.column + it.columnSpan
            }
            GroupEditing.Arrangement(next, at)
        }

    private fun arrange(groupId: String, change: (Workspace) -> GroupEditing.Arrangement): EditResult = withDraftLock { markDraft ->
        var location: CreatedPlacement? = null
        val result = editWithLocked({ w ->
            val r = change(w)
            val aligned = dev.mollikey.core.edit.RowAlignmentEditing.afterEdit(w, r.workspace)
            val at = aligned.location(groupId, r.placement.row, r.placement.column)
            location = CreatedPlacement(groupId, at.row, at.column, groupId)
            aligned.workspace to null
        }, markDraft)
        if (result is EditResult.Applied) result.copy(createdPlacement = location) else result
    }
    override fun replacePlacementButton(groupId: String, row: Int, column: Int, buttonId: String) =
        edit { GroupEditing.replacePlacementButton(it, groupId, row, column, buttonId) }

    override fun setPlacementBackground(groupId: String, expected: Set<Placement>, background: String?) =
        edit { GroupEditing.setPlacementBackground(it, groupId, expected, background) }
    override fun removePlacements(groupId: String, expected: Set<Placement>) =
        edit { GroupEditing.removePlacements(it, groupId, expected) }

    override fun createGroupVariant(name: String, baseGroupId: String) =
        editWith { GroupVariantEditing.create(it, name, baseGroupId) }

    override fun renameGroupVariant(variantId: String, name: String) =
        edit { GroupVariantEditing.rename(it, variantId, name) }

    override fun setVariantButtonReplacement(variantId: String, buttonId: String, replaceWithButtonId: String?) =
        edit { GroupVariantEditing.setButtonReplacement(it, variantId, buttonId, replaceWithButtonId) }

    override fun setVariantBindingOverride(variantId: String, buttonId: String, trigger: Trigger, effect: Effect?, stepDistanceDp: Float?) =
        edit { GroupVariantEditing.setBindingOverride(it, variantId, buttonId, trigger, effect, stepDistanceDp) }

    override fun deleteGroupVariant(variantId: String) =
        edit { GroupVariantEditing.delete(it, variantId) }

    override fun createStyleProfile(name: String) = editWith { StyleEditing.createStyleProfile(it, name) }
    override fun renameStyleProfile(profileId: String, name: String) = edit { StyleEditing.renameStyleProfile(it, profileId, name) }
    override fun setStyleProfileLook(profileId: String, look: StyleLook, props: StyleProperties) = edit { StyleEditing.setStyleProfileLook(it, profileId, look, props) }
    override fun detachStyle(user: StyleUser) = editWith { StyleEditing.detachStyle(it, user) }
    override fun styleUsage(profileId: String): StyleUsage? = draftWorkspace()?.let { StyleEditing.usage(it, profileId) }
    override fun styleUsages(): Map<String, StyleUsage> = draftWorkspace()?.let { ws ->
        val keyboards = KeyboardEditing.usage(ws)
        ws.styleProfiles.associate { it.id to StyleEditing.usage(ws, it.id, keyboards) }
    } ?: emptyMap()
    override fun createTheme(name: String) = editWith { StyleEditing.createTheme(it, name) }
    override fun renameTheme(themeId: String, name: String) = edit { StyleEditing.renameTheme(it, themeId, name) }
    override fun setThemeStyle(themeId: String, slot: ThemeSlot, profileId: String?) = edit { StyleEditing.setThemeStyle(it, themeId, slot, profileId) }
    override fun copyTheme(themeId: String) = editWith { StyleEditing.copyTheme(it, themeId) }
    override fun setGroupStyleProfile(groupId: String, profileId: String?) = edit { StyleEditing.setGroupStyleProfile(it, groupId, profileId) }
    override fun setGroupStyleOverride(groupId: String, override: StyleProperties?) = edit { StyleEditing.setGroupStyleOverride(it, groupId, override) }
    override fun setKeyboardStyleOverride(keyboardId: String, override: StyleProperties?) = edit { StyleEditing.setKeyboardStyleOverride(it, keyboardId, override) }

    override fun createFeedbackProfile(name: String) = editWith { FeedbackEditing.createFeedbackProfile(it, name) }
    override fun renameFeedbackProfile(profileId: String, name: String) = edit { FeedbackEditing.renameFeedbackProfile(it, profileId, name) }
    override fun setFeedbackProfileSettings(profileId: String, settings: FeedbackProfile) = edit { FeedbackEditing.setFeedbackProfileSettings(it, profileId, settings) }
    override fun detachFeedback(user: FeedbackUser) = editWith { FeedbackEditing.detachFeedback(it, user) }
    override fun setFeedbackProfileFor(user: FeedbackUser, profileId: String?) = edit { FeedbackEditing.setFeedbackProfile(it, user, profileId) }
    override fun setGroupFeedbackOverride(groupId: String, override: FeedbackProfile?) = edit { FeedbackEditing.setGroupFeedbackOverride(it, groupId, override) }
    override fun feedbackUsages(): Map<String, FeedbackUsage> = draftWorkspace()?.let { ws ->
        val keyboards = KeyboardEditing.usage(ws)
        ws.feedbackProfiles.associate { it.id to FeedbackEditing.usage(ws, it.id, keyboards) }
    } ?: emptyMap()

    override fun createLanguageProfile(name: String, languageTag: String) = editWith { LanguageEditing.createLanguageProfile(it, name, languageTag) }
    override fun renameLanguageProfile(profileId: String, name: String) = edit { LanguageEditing.renameLanguageProfile(it, profileId, name) }
    override fun setLanguageTag(profileId: String, languageTag: String) = edit { LanguageEditing.setLanguageTag(it, profileId, languageTag) }
    override fun setWritingSystems(profileId: String, writingSystemIds: List<String>) = edit { LanguageEditing.setWritingSystems(it, profileId, writingSystemIds) }
    override fun setInputMethod(profileId: String, method: InputMethodKind) = edit { LanguageEditing.setInputMethod(it, profileId, method) }
    override fun installPack(bytes: ByteArray): PackResult = withDraftLock { markDraft ->
        val pack = when (val r = dev.mollikey.core.edit.PackArchive.read(bytes)) {
            is dev.mollikey.core.edit.PackArchive.Read.Refused -> return@withDraftLock PackResult.Rejected(r.problems)
            is dev.mollikey.core.edit.PackArchive.Read.Ok -> r.pack
        }
        val ws = draftWorkspace() ?: return@withDraftLock PackResult.Unavailable("The draft can't be read; fix it in the JSON editor first")
        // Pictures and sounds pass the same checks as a picked file, and get files of their own in MolliKey's store.
        val pending = LinkedHashMap<String, ByteArray>()
        val assets = pack.workspace.assets.map { a ->
            if (!a.isUserFile) return@map a
            val data = pack.assets[a.id] ?: return@withDraftLock PackResult.Rejected(listOf("The pack's '${a.name ?: a.id}' has no file"))
            val ok = when (val c = AssetIngest.check(data, soundLength = soundLength, decodes = decodes)) { is AssetIngest.Result.Refused -> return@withDraftLock PackResult.Rejected(listOf("'${a.name ?: a.id}': ${c.reason}")); is AssetIngest.Result.Accepted -> c }
            AssetStore.newPath(ok.kind.extension).also { pending[it] = data }.let { a.copy(path = it) }
        }
        val installed = try { dev.mollikey.core.edit.Packs.install(ws, pack.copy(workspace = pack.workspace.copy(assets = assets))) }
            catch (e: dev.mollikey.core.edit.Refusal) { return@withDraftLock PackResult.Unavailable(e.message ?: "Not possible") }
        when (val c = Compiler.compile(installed.workspace)) {
            is CompileResult.Rejected -> PackResult.Rejected(listOf("The pack doesn't fit with your keyboards"), c.report)
            is CompileResult.Ok -> try {
                pending.forEach { (path, data) -> assetStore.write(path, data) }
                val record = installed.workspace.packs.first { it.id == pack.manifest.id }
                packPayloadStore?.stage(record, pack.words, pack.lexicons)
                nextLabel = "Installed ${record.name}"
                val json = Codec.encode(installed.workspace)
                saveDraft(json, onDraftChanged = markDraft)
                PackResult.Installed(installed.workspace.packs.first { it.id == pack.manifest.id }, pack.words, installed.notes,
                    DraftState(installed.workspace, c.bundle, c.report, sourceDigest = Compiler.sha256(json)), pack.lexicons)
            } catch (_: IOException) {
                pending.keys.forEach { assetStore.delete(it) }
                PackResult.Unavailable("Could not save this pack. Try installing the pack file again.")
            }
        }
    }

    override fun removePack(packId: String) = edit { dev.mollikey.core.edit.Packs.remove(it, packId).first }

    override fun readOnlyObjects(): Set<ObjectRef> = draftWorkspace()?.let { dev.mollikey.core.edit.Packs.owned(it) } ?: emptySet()

    override fun barTools(keyboardId: String): List<Pair<String, dev.mollikey.core.model.BarTools.Tool?>> {
        val ws = draftWorkspace() ?: return emptyList()
        val g = ws.keyboards.firstOrNull { it.id == keyboardId }?.toolbarGroupId ?: return emptyList()
        return dev.mollikey.core.edit.BarEditing.tools(ws, g)
    }
    override fun addBarTool(keyboardId: String, toolKey: String) = editWith { ws ->
        val own = dev.mollikey.core.edit.BarEditing.ownBar(ws, keyboardId, dev.mollikey.core.edit.Packs.owned(ws))
        dev.mollikey.core.edit.BarEditing.addTool(own.workspace, own.groupId, toolKey).first to own.keyboardId
    }
    override fun removeBarTool(keyboardId: String, position: Int) = editWith { ws ->
        val own = dev.mollikey.core.edit.BarEditing.ownBar(ws, keyboardId, dev.mollikey.core.edit.Packs.owned(ws))
        dev.mollikey.core.edit.BarEditing.removeTool(own.workspace, own.groupId, position) to own.keyboardId
    }
    override fun restoreBuiltIns() = edit { dev.mollikey.core.edit.BuiltInSync.restoreAll(it, builtIn()) }
    override fun restoreOriginal(ref: ObjectRef) = edit { dev.mollikey.core.edit.BuiltInSync.restoreOriginal(it, builtIn(), ref) }
    override fun editedBuiltIns(): Set<ObjectRef> = draftWorkspace()?.let { dev.mollikey.core.edit.BuiltInSync.edited(it) } ?: emptySet()
    override fun setKeySymbol(buttonId: String, symbol: String?) = edit { dev.mollikey.core.edit.ButtonEditing.setSymbol(it, buttonId, symbol) }
    override fun setLanguageRules(profileId: String, rules: List<dev.mollikey.core.model.TextRule>) = edit { LanguageEditing.setRules(it, profileId, rules) }
    override fun detachLanguage(keyboardId: String) = editWith { LanguageEditing.detachLanguage(it, keyboardId) }
    override fun languageUsages(): Map<String, LanguageUsage> = draftWorkspace()?.let { ws ->
        val keyboards = KeyboardEditing.usage(ws)
        ws.languageProfiles.associate { it.id to LanguageEditing.usage(ws, it.id, keyboards) }
    } ?: emptyMap()
    override fun createWritingSystem(name: String, script: String, direction: TextDirection) = editWith { LanguageEditing.createWritingSystem(it, name, script, direction) }
    override fun setWritingSystemDirection(writingSystemId: String, direction: TextDirection) = edit { LanguageEditing.setWritingSystemDirection(it, writingSystemId, direction) }

    // --- Assets (D40) ---------------------------------------------------------------------------------------------

    override fun addAsset(name: String, bytes: ByteArray): EditResult = withDraftLock { markDraft ->
        val ok = when (val c = AssetIngest.check(bytes, soundLength = soundLength, decodes = decodes)) { is AssetIngest.Result.Refused -> return@withDraftLock EditResult.Unavailable(c.reason); is AssetIngest.Result.Accepted -> c }
        val path = AssetStore.newPath(ok.kind.extension)
        try { assetStore.write(path, bytes) } catch (_: IOException) { return@withDraftLock assetWriteFailure() }
        editWithLocked({ AssetEditing.add(it, name, ok.kind, path, ok.sha256, ok.size) }, markDraft)
            .also { if (it !is EditResult.Applied) assetStore.delete(path) }
    }

    override fun renameAsset(assetId: String, name: String) = edit { AssetEditing.rename(it, assetId, name) }

    override fun replaceAssetFile(assetId: String, bytes: ByteArray): EditResult = withDraftLock { markDraft ->
        val ok = when (val c = AssetIngest.check(bytes, soundLength = soundLength, decodes = decodes)) { is AssetIngest.Result.Refused -> return@withDraftLock EditResult.Unavailable(c.reason); is AssetIngest.Result.Accepted -> c }
        val oldPath = draftWorkspace()?.assets?.firstOrNull { it.id == assetId }?.path
        val path = AssetStore.newPath(ok.kind.extension)
        try { assetStore.write(path, bytes) } catch (_: IOException) { return@withDraftLock assetWriteFailure() }
        val r = editWithLocked({ AssetEditing.replaceFile(it, assetId, ok.kind, path, ok.sha256, ok.size) to null }, markDraft)
        if (r is EditResult.Applied) oldPath?.let { deleteOwnedIfUnused(it, r.state.workspace) } else assetStore.delete(path)
        r
    }

    override fun copyAsset(assetId: String): EditResult = withDraftLock { markDraft ->
        val a = draftWorkspace()?.assets?.firstOrNull { it.id == assetId } ?: return@withDraftLock EditResult.Unavailable("There is no asset '$assetId'")
        if (!a.isUserFile) return@withDraftLock editWithLocked({ AssetEditing.copy(it, assetId, a.path) }, markDraft)   // built-in content needs no file copy
        val bytes = assetStore.read(a.path) ?: return@withDraftLock EditResult.Unavailable("The file of '${a.name ?: a.id}' is missing")
        val path = AssetStore.newPath(a.path.substringAfterLast('.'))
        try { assetStore.write(path, bytes) } catch (_: IOException) { return@withDraftLock assetWriteFailure() }
        editWithLocked({ AssetEditing.copy(it, assetId, path) }, markDraft)
            .also { if (it !is EditResult.Applied) assetStore.delete(path) }
    }

    override fun deleteAsset(assetId: String): EditResult = withDraftLock { markDraft ->
        val path = draftWorkspace()?.assets?.firstOrNull { it.id == assetId }?.path
        val r = editWithLocked({ AssetEditing.delete(it, assetId) to null }, markDraft)
        if (r is EditResult.Applied && path != null) deleteOwnedIfUnused(path, r.state.workspace)
        r
    }

    /** An owned file goes only when no record in the draft and no stored generation still needs it. */
    private fun deleteOwnedIfUnused(path: String, ws: Workspace?) {
        if (!path.startsWith("user/") || ws == null || ws.assets.any { it.path == path }) return
        val current = active()
        if (current.activePointerUnreadable || current.bundle.assets.values.any { it.path == path }) return
        if (runCatching { store.hasPreservedDraftRecovery() }.getOrDefault(true)) return
        assetStore.delete(path)
    }

    override fun assetUsages(): Map<String, AssetUsage> = draftWorkspace()?.let { ws ->
        val keyboards = KeyboardEditing.usage(ws)
        ws.assets.associate { it.id to AssetEditing.usage(ws, it.id, keyboards) }
    } ?: emptyMap()

    override fun assetBytes(assetId: String): ByteArray? =
        draftWorkspace()?.assets?.firstOrNull { it.id == assetId }?.takeIf { it.isUserFile }?.let { assetStore.read(it.path) }

    override fun exportKeyboardArchive(keyboardId: String): ArchiveExport {
        val ws = draftWorkspace() ?: return ArchiveExport.Unavailable("The draft can't be read; fix it in the JSON editor first")
        val p = KeyboardPackages.export(ws, keyboardId) ?: return ArchiveExport.Unavailable("No keyboard '$keyboardId' in the draft")
        return when (val w = KeyboardArchive.write(p) { a -> assetStore.read(a.path) }) {
            is KeyboardArchive.Written.Refused -> ArchiveExport.Unavailable(w.reason)
            is KeyboardArchive.Written.Ok -> ArchiveExport.Exported(w.bytes, keyboardId, w.notes)
        }
    }

    override fun importKeyboardArchive(bytes: ByteArray): ImportResult = withDraftLock { markDraft ->
        if (!KeyboardArchive.isArchive(bytes)) return@withDraftLock importKeyboardLocked(bytes.toString(Charsets.UTF_8), markDraft)
        val read = when (val r = KeyboardArchive.read(bytes)) { is KeyboardArchive.Read.Refused -> return@withDraftLock ImportResult.Rejected(r.problems); is KeyboardArchive.Read.Ok -> r }
        KeyboardPackages.check(read.pkg).takeIf { it.isNotEmpty() }?.let { return@withDraftLock ImportResult.Rejected(it) }
        val ws = draftWorkspace() ?: return@withDraftLock ImportResult.Unavailable("The draft can't be read; fix it in the JSON editor first")
        // Each packaged file passes the same checks as a picked file and must be what its record says it is.
        val pending = LinkedHashMap<String, ByteArray>()
        val assets = read.pkg.workspace.assets.map { a ->
            if (!a.isUserFile) return@map a
            val data = read.files.getValue(a.id)
            val ok = when (val c = AssetIngest.check(data, soundLength = soundLength, decodes = decodes)) { is AssetIngest.Result.Refused -> return@withDraftLock ImportResult.Rejected(listOf("Asset '${a.name ?: a.id}': ${c.reason}")); is AssetIngest.Result.Accepted -> c }
            if (ok.kind.type != a.type && !(a.type == AssetType.ICON && ok.kind.type == AssetType.IMAGE))
                return@withDraftLock ImportResult.Rejected(listOf("Asset '${a.name ?: a.id}' is declared ${a.type.name.lowercase()} but its file is ${ok.kind.type.name.lowercase()}"))
            // Same id, same described content already here: point at the existing owned file, so the merge reuses it.
            val existing = ws.assets.firstOrNull { it.id == a.id }
            if (existing != null && existing.isUserFile && existing.copy(path = a.path) == a && assetStore.exists(existing.path)) a.copy(path = existing.path)
            else AssetStore.newPath(ok.kind.extension).also { pending[it] = data }.let { a.copy(path = it) }
        }
        val merged = KeyboardPackages.merge(ws, read.pkg.copy(workspace = read.pkg.workspace.copy(assets = assets)))
        when (val c = Compiler.compile(merged.workspace)) {
            is CompileResult.Rejected -> ImportResult.Rejected(listOf("The keyboard doesn't fit into this configuration"), c.report)
            is CompileResult.Ok -> try {
                pending.forEach { (path, data) -> if (merged.workspace.assets.any { it.path == path }) assetStore.write(path, data) }
                val json = Codec.encode(merged.workspace)
                saveDraft(json, onDraftChanged = markDraft)
                ImportResult.Imported(merged.keyboardId, merged.renamed.size, merged.reused.size, merged.added,
                    DraftState(merged.workspace, c.bundle, c.report, sourceDigest = Compiler.sha256(json)))
            } catch (_: IOException) {
                pending.keys.forEach { assetStore.delete(it) }
                ImportResult.Unavailable("Could not save this keyboard. Try importing the file again.")
            }
        }
    }

    override fun setLayoutSpacing(layoutId: String, horizontalGap: Float?, verticalGap: Float?, padding: Float) =
        edit { AuthoringEditing.setLayoutSpacing(it, layoutId, horizontalGap, verticalGap, padding) }
    override fun setLayoutDirection(layoutId: String, direction: dev.mollikey.core.model.HorizontalDirection) = edit { AuthoringEditing.setLayoutDirection(it, layoutId, direction) }
    override fun setAppKeyHeight(dp: Float?) = edit { AppSettingsEditing.setAppKeyHeight(it, dp) }
    override fun setAppKeySpacing(dp: Float?) = edit { AppSettingsEditing.setAppKeySpacing(it, dp) }
    override fun setAppKeyPreview(on: Boolean?) = edit { AppSettingsEditing.setAppKeyPreview(it, on) }
    override fun setAppAutoCapitalize(on: Boolean?) = edit { AppSettingsEditing.setAppAutoCapitalize(it, on) }
    override fun setAppDoubleSpacePeriod(on: Boolean?) = edit { AppSettingsEditing.setAppDoubleSpacePeriod(it, on) }
    override fun setKeyboardKeyHeight(keyboardId: String, dp: Float?) = edit { AppSettingsEditing.setKeyboardKeyHeight(it, keyboardId, dp) }
    override fun setGroupKeyHeight(groupId: String, dp: Float?) = edit { AppSettingsEditing.setGroupKeyHeight(it, groupId, dp) }
    override fun setAppFeedback(feedback: FeedbackProfile?) = edit { AppSettingsEditing.setAppFeedback(it, feedback) }
    override fun setAppInteraction(timing: dev.mollikey.core.model.InteractionTiming?) = edit { AppSettingsEditing.setAppInteraction(it, timing) }
    override fun setInteractionTiming(target: TimingTarget, timing: dev.mollikey.core.model.InteractionTiming) = edit { AuthoringEditing.setTiming(it, target, timing) }
    override fun createPayload(text: String?, imageAssetId: String?, audioAssetId: String?, deliveryPolicyId: String?) =
        editWith { AuthoringEditing.createPayload(it, text, imageAssetId, audioAssetId, deliveryPolicyId) }
    override fun setPayload(payloadId: String, text: String?, imageAssetId: String?, audioAssetId: String?, deliveryPolicyId: String?) =
        edit { AuthoringEditing.setPayload(it, payloadId, text, imageAssetId, audioAssetId, deliveryPolicyId) }
    override fun createDeliveryPolicy(playAudio: Boolean, speakText: Boolean, commitText: Boolean, commitImage: Boolean, commitAudio: Boolean, textIfMediaRefused: Boolean) =
        editWith { AuthoringEditing.createDeliveryPolicy(it, playAudio, speakText, commitText, commitImage, commitAudio, textIfMediaRefused) }
    override fun setDeliveryPolicy(policyId: String, playAudio: Boolean, speakText: Boolean, commitText: Boolean, commitImage: Boolean, commitAudio: Boolean, textIfMediaRefused: Boolean) =
        edit { AuthoringEditing.setDeliveryPolicy(it, policyId, playAudio, speakText, commitText, commitImage, commitAudio, textIfMediaRefused) }
    override fun deleteDeliveryPolicy(policyId: String) =
        edit { AuthoringEditing.deleteDeliveryPolicy(it, policyId) }

    override fun draftFromActive(): DraftState? = withDraftLock { markDraft ->
        val source = active().generation?.let(store::sourceOf) ?: return@withDraftLock null
        val decoded = Codec.decode(source) as? Codec.Result.Ok ?: return@withDraftLock null
        val compiled = Compiler.compile(decoded.workspace) as? CompileResult.Ok ?: return@withDraftLock null
        try {
            replaceDraft(source, onDraftChanged = markDraft)
            DraftState(decoded.workspace, compiled.bundle, compiled.report, notes = decoded.notes,
                sourceDigest = Compiler.sha256(source))
        } catch (_: IOException) { replacementFailure() }
    }

    override fun createButton(text: String) = editWith { ButtonEditing.createButton(it, text) }
    override fun setButtonPresentation(buttonId: String, text: String?, iconAssetId: String?, imageAssetId: String?, description: String?) =
        edit { ButtonEditing.setPresentation(it, buttonId, text, iconAssetId, imageAssetId, description) }
    override fun setButtonStyleProfile(buttonId: String, styleProfileId: String?) = edit { ButtonEditing.setStyleProfile(it, buttonId, styleProfileId) }
    override fun setButtonStyleOverride(buttonId: String, override: StyleProperties) = edit { ButtonEditing.setStyleOverride(it, buttonId, override) }
    override fun removeButtonStyleOverride(buttonId: String) = edit { ButtonEditing.removeStyleOverride(it, buttonId) }
    override fun setButtonFeedbackOverride(buttonId: String, override: FeedbackProfile) = edit { ButtonEditing.setFeedbackOverride(it, buttonId, override) }
    override fun removeButtonFeedbackOverride(buttonId: String) = edit { ButtonEditing.removeFeedbackOverride(it, buttonId) }

    override fun createState(id: String, values: List<String>, initial: String, lifetime: StateLifetime, resetValue: String?) =
        editWith { StateEditing.createState(it, id, values, initial, lifetime, resetValue) }
    override fun setStateInitial(stateId: String, value: String) = edit { StateEditing.setInitial(it, stateId, value) }
    override fun setStateLifetime(stateId: String, lifetime: StateLifetime, resetValue: String?) = edit { StateEditing.setLifetime(it, stateId, lifetime, resetValue) }
    override fun addStateValue(stateId: String, value: String) = edit { StateEditing.addValue(it, stateId, value) }
    override fun addStateVariant(buttonId: String, variant: StateVariant) = edit { StateEditing.addVariant(it, buttonId, variant) }
    override fun setVariantConditions(buttonId: String, conditions: List<StateCondition>, newConditions: List<StateCondition>,
                                      variantIndex: Int?, expectedVariant: StateVariant?) =
        edit { StateEditing.setVariantConditions(it, buttonId, conditions, newConditions, variantIndex, expectedVariant) }
    override fun setVariantPresentation(buttonId: String, conditions: List<StateCondition>, text: String?, iconAssetId: String?, imageAssetId: String?, description: String?,
                                        variantIndex: Int?, expectedVariant: StateVariant?) =
        edit { StateEditing.setVariantPresentation(it, buttonId, conditions, text, iconAssetId, imageAssetId, description, variantIndex, expectedVariant) }
    override fun setVariantSymbol(buttonId: String, conditions: List<StateCondition>, symbol: String?,
                                  variantIndex: Int?, expectedVariant: StateVariant?) =
        edit { StateEditing.setVariantSymbol(it, buttonId, conditions, symbol, variantIndex, expectedVariant) }
    override fun setVariantBinding(buttonId: String, conditions: List<StateCondition>, trigger: Trigger, effect: Effect?,
                                   variantIndex: Int?, expectedVariant: StateVariant?, stepDistanceDp: Float?) =
        edit { StateEditing.setVariantBinding(it, buttonId, conditions, trigger, effect, variantIndex, expectedVariant, stepDistanceDp) }
    override fun setVariantStyleOverride(buttonId: String, conditions: List<StateCondition>, override: StyleProperties?,
                                         variantIndex: Int?, expectedVariant: StateVariant?) =
        edit { StateEditing.setVariantStyleOverride(it, buttonId, conditions, override, variantIndex, expectedVariant) }
    override fun removeStateVariant(buttonId: String, conditions: List<StateCondition>, variantIndex: Int?, expectedVariant: StateVariant?) =
        edit { StateEditing.removeVariant(it, buttonId, conditions, variantIndex, expectedVariant) }

    override fun popupOnlyGroups(): Set<String> = draftWorkspace()?.let(GroupEditing::popupOnlyGroups) ?: emptySet()
    override fun groupsUsingLayout(layoutId: String): List<String> = draftWorkspace()?.let { GroupEditing.groupsUsingLayout(it, layoutId) } ?: emptyList()

    override fun groupPreview(groupId: String): GroupPreview? {
        val ws = draftWorkspace() ?: return null
        val (preview, keyboardId) = try { GroupEditing.previewWorkspace(ws, groupId) } catch (e: Refusal) { return null }
        return (Compiler.compile(preview) as? CompileResult.Ok)?.let { GroupPreview(it.bundle, keyboardId) }
    }

    override fun keyboardsUsing(ref: ObjectRef): List<String> = draftWorkspace()?.let { KeyboardEditing.keyboardsUsing(it, ref) } ?: emptyList()
    override fun keyboardUsage(): Map<ObjectRef, List<String>> = draftWorkspace()?.let(KeyboardEditing::usage) ?: emptyMap()

    override fun setRepeat(buttonId: String, enabled: Boolean) = edit { Editing.setRepeat(it, buttonId, enabled) }

    override fun setRepeatTiming(buttonId: String, initialDelayMs: Long?, intervalMs: Long?) =
        edit { Editing.setRepeatTiming(it, buttonId, initialDelayMs, intervalMs) }

    override fun detachCopy(groupId: String, row: Int, column: Int): EditResult = withDraftLock { markDraft ->
        val ws = draftWorkspace() ?: return@withDraftLock EditResult.Unavailable("The draft can't be read")
        val at = Editing.placementAt(ws, groupId, row, column)
            ?: return@withDraftLock EditResult.Unavailable("This key comes from a variant; it can only be changed everywhere")
        editWithLocked({ w -> Editing.detachCopy(w, at).let { (next, id) -> next to id } }, markDraft)
    }

    override fun isolateKeyForKeyboard(keyboardId: String, groupId: String, row: Int, column: Int): EditResult = withDraftLock { markDraft ->
        var location: CreatedPlacement? = null
        val result = editWithLocked({ w ->
            val local = dev.mollikey.core.edit.KeyIsolation.forKeyboard(w, keyboardId, groupId, row, column)
            location = CreatedPlacement(local.groupId, row, column, local.contextGroupId)
            local.workspace to local.buttonId
        }, markDraft)
        if (result is EditResult.Applied) result.copy(createdPlacement = location) else result
    }

    override fun builtInObjects(): Set<ObjectRef> = builtInIds
    private val builtInIds: Set<ObjectRef> by lazy { dev.mollikey.core.model.References.objects(builtIn()).map { it.first }.toSet() }

    override fun resetDraft(): DraftState = withDraftLock { markDraft ->
        val json = builtInJson
        try { replaceDraft(json, onDraftChanged = markDraft) } catch (_: IOException) { return@withDraftLock replacementFailure() }
        stateOf(json)
    }

    override fun activate(): ActivateResult = withDraftAndActiveLock { _, markActive ->
        val source = try { draftJson() } catch (_: IOException) { return@withDraftAndActiveLock ActivateResult.Unreadable(DRAFT_READ_FAILURE) }
        activateSourceLocked(source, onActivated = markActive)
    }

    override fun activateIfCurrent(draft: DraftState): ActivateResult? = withDraftAndActiveLock { _, markActive ->
        val source = try { draftJson() } catch (_: IOException) { return@withDraftAndActiveLock null }
        if (publicationOf(draft, source) != DraftPublication.READY) return@withDraftAndActiveLock null
        val precompiled = memo?.takeIf { it.json == source && it.compiled is CompileResult.Ok }?.compiled as? CompileResult.Ok
        activateSourceLocked(source, precompiled, onActivated = markActive)
    }

    override fun activateJson(source: String, edited: Boolean): JsonActivation = withDraftAndActiveLock { markDraft, markActive ->
        if (!edited) {
            val savedDraft = try { draftJson() } catch (_: IOException) {
                return@withDraftAndActiveLock JsonActivation(ActivateResult.Unreadable(DRAFT_READ_FAILURE), false)
            }
            if (source != savedDraft) {
                return@withDraftAndActiveLock JsonActivation(ActivateResult.Failed("The saved draft changed. Reopen JSON to load it."), false)
            }
        }
        val checked = if (edited) saveDraftJsonLocked(source, markDraft) else null
        if (checked == CheckResult.SaveFailed) {
            return@withDraftAndActiveLock JsonActivation(ActivateResult.Failed(
                "Could not save your changes. Try Activate again.",
                ActivateResult.StorageFailure.SAVE_DRAFT,
            ), false)
        }
        if (checked is CheckResult.Unreadable) {
            return@withDraftAndActiveLock JsonActivation(ActivateResult.Unreadable(checked.message), checked.persisted)
        }
        JsonActivation(activateSourceLocked(source, onActivated = markActive), edited)
    }

    private fun compileSource(source: String, workspace: Workspace): CompileResult =
        // An in-memory built-in refresh may differ from the exact source published.
        memo?.takeIf { it.json == source && it.workspace == workspace }?.compiled ?: Compiler.compile(workspace)

    private fun activateSourceLocked(
        source: String,
        precompiled: CompileResult.Ok? = null,
        onActivated: (ActiveConfiguration) -> Unit,
    ): ActivateResult = synchronized(activeLock) {
        val compiled = precompiled ?: run {
            val workspace = when (val d = Codec.decode(source)) {
                is Codec.Result.Failure -> return ActivateResult.Unreadable(d.message)
                is Codec.Result.Ok -> d.workspace
            }
            when (val r = Compiler.compile(workspace)) {
                is CompileResult.Rejected -> return ActivateResult.Invalid(r.report)
                is CompileResult.Ok -> r
            }
        }
        val generation = try {
            store.activate(compiled, sourceJson = source, recompile = ::recompileGeneration)
        } catch (_: IOException) {
            return publicationFailure()
        } catch (_: IllegalStateException) {
            return publicationFailure()
        }
        val now = ActiveConfiguration(compiled.bundle, generation, ActiveConfiguration.Source.ACTIVE)
        cached = generation to now
        onActivated(now)
        return ActivateResult.Activated(generation, compiled.report)
    }

    private fun notifyActiveListeners(now: ActiveConfiguration) {
        listeners.forEach { it(now) }
    }

    private inline fun <T> withDraftLock(block: (markDraftDirty: () -> Unit) -> T): T {
        var dirty = false
        val result = synchronized(draftLock) { block { dirty = true } }
        if (dirty) draftChanged()
        return result
    }

    private inline fun <T> withDraftAndActiveLock(
        block: (markDraftDirty: () -> Unit, markActive: (ActiveConfiguration) -> Unit) -> T,
    ): T {
        var dirty = false
        var activated: ActiveConfiguration? = null
        val result = synchronized(draftLock) {
            block({ dirty = true }, { activated = it })
        }
        if (dirty) draftChanged()
        activated?.let(::notifyActiveListeners)
        return result
    }

    override fun observeActive(listener: (ActiveConfiguration) -> Unit): Subscription {
        listeners += listener
        return Subscription { listeners -= listener }
    }

    override fun observeDraft(listener: () -> Unit): Subscription {
        draftListeners += listener
        return Subscription { draftListeners -= listener }
    }

    override fun retainedPackPayloads(): Set<dev.mollikey.core.model.PackPayloadRef>? = synchronized(draftLock) {
        val sources = try {
            if (store.hasPreservedDraftRecovery()) return null
            listOf(draftJson()) + undoStack + redoStack + store.retainedSources()
        } catch (_: IOException) {
            return null
        }
        val refs = LinkedHashSet<dev.mollikey.core.model.PackPayloadRef>()
        for ((index, source) in sources.withIndex()) {
            val ws = if (index == 0) {
                memo?.takeIf { it.json == source }?.workspace ?: (Codec.decode(source) as? Codec.Result.Ok)?.workspace
            } else {
                (Codec.decode(source) as? Codec.Result.Ok)?.workspace
            } ?: return null
            refs += ws.packs.map { dev.mollikey.core.model.PackPayloadRef(it.id, it.payloadDigest) }
        }
        return refs
    }

    private fun draftChanged() { draftListeners.forEach { listener -> runCatching { listener() } } }

    private fun activeGenerationSource(): String? {
        val noActivePointer = synchronized(activeLock) {
            cached == null && runCatching { store.readActiveGeneration() == null }.getOrDefault(false)
        }
        val gen = if (noActivePointer) null else active().generation
        return gen?.let { store.sourceOf(it) }
    }

    override fun dictionaryPacks(): List<dev.mollikey.core.model.InstalledPack> = synchronized(draftLock) {
        val json = try { draftJson() } catch (_: IOException) { null }
        if (json != null) {
            memo?.takeIf { it.json == json }?.let { cached ->
                if (cached.compiled is CompileResult.Ok) return cached.workspace.packs
                if (cached.compiled is CompileResult.Rejected) {
                    val source = activeGenerationSource() ?: return emptyList()
                    return (Codec.decode(source) as? Codec.Result.Ok)?.workspace?.packs.orEmpty()
                }
            }
            if (json == builtInJson && builtInWorkspace.packs.isEmpty()) {
                val activeSource = activeGenerationSource() ?: return emptyList()
                val activePacks = (Codec.decode(activeSource) as? Codec.Result.Ok)?.workspace?.packs.orEmpty()
                if (activePacks.isEmpty()) return emptyList()
            }
            val decoded = Codec.decode(json) as? Codec.Result.Ok
            if (decoded != null) {
                // Skip full compilation on cold start when neither draft nor active generation carries any pack.
                if (decoded.workspace.packs.isEmpty()) {
                    val activeSource = activeGenerationSource() ?: return emptyList()
                    val activePacks = (Codec.decode(activeSource) as? Codec.Result.Ok)?.workspace?.packs.orEmpty()
                    if (activePacks.isEmpty()) return emptyList()
                }
                val current = stateOf(json)
                if (current.bundle != null) return current.workspace!!.packs
            }
        }
        val source = activeGenerationSource() ?: return emptyList()
        return (Codec.decode(source) as? Codec.Result.Ok)?.workspace?.packs.orEmpty()
    }

    // --- internals ------------------------------------------------------------------------------------------------

    private fun unreadableDraft() = DraftState(null, null, null, DRAFT_READ_FAILURE)

    private fun assetWriteFailure() = EditResult.Unavailable("Could not save the file. Try again.")

    private fun replacementFailure() =
        DraftState(null, null, null, "Could not save the replacement draft. Try again.")

    private fun publicationFailure() = ActivateResult.Failed(
        "Your changes are saved. The keyboard still uses the previous version. Try again.",
        ActivateResult.StorageFailure.PUBLISH,
    )

    // --- The draft: one writer, remembered, undoable (D46) -------------------------------------------------------------

    /** The last draft text with its decoded workspace and compile result: an edit no longer decodes and compiles twice. */
    private data class Memo(val json: String, val workspace: Workspace, val compiled: CompileResult?, val notes: List<String>)
    private var memo: Memo? = null
    /** Earlier draft texts (most recent last) and undone ones, for undo and redo; bounded, in memory only. */
    private val undoStack = ArrayDeque<String>()
    private val redoStack = ArrayDeque<String>()
    /** What each change was, for "Undo: ..." (parallel to the stacks); set just before the change by [nameNextChange]. */
    private val undoLabels = ArrayDeque<String>()
    private val redoLabels = ArrayDeque<String>()
    private var nextLabel: String? = null

    override fun nameNextChange(label: String) = synchronized(draftLock) { nextLabel = label }
    override fun undoLabel(): String? = synchronized(draftLock) { undoLabels.lastOrNull() }
    override fun redoLabel(): String? = synchronized(draftLock) { redoLabels.lastOrNull() }

    /** Every draft write goes through here, so each one an author made can be undone. */
    private fun saveDraft(json: String, undoable: Boolean = true, onDraftChanged: () -> Unit) =
        saveDraft(json, synchronized(draftFileLock) { store.loadDraft() } ?: builtInJson, undoable, onDraftChanged)

    private fun saveDraft(json: String, before: String, undoable: Boolean, onDraftChanged: () -> Unit) {
        synchronized(draftFileLock) { store.saveDraft(json) }
        if (undoable && before != json) {
            undoStack.addLast(before); undoLabels.addLast(nextLabel ?: "the last change")
            while (undoStack.size > MAX_UNDO) { undoStack.removeFirst(); undoLabels.removeFirst() }
            redoStack.clear(); redoLabels.clear()
        }
        if (undoable) nextLabel = null
        onDraftChanged()
    }

    private fun replaceDraft(json: String, onDraftChanged: () -> Unit) {
        val before = try {
            synchronized(draftFileLock) { store.loadDraft() } ?: builtInJson
        } catch (_: IOException) {
            synchronized(draftFileLock) { store.replaceUnreadableDraft(json) }
            // Keep older undo/redo entries. Recovery preserves the unreadable draft outside that text history.
            nextLabel = null
            onDraftChanged()
            return
        }
        saveDraft(json, before, undoable = true, onDraftChanged = onDraftChanged)
    }

    private fun draftWorkspace(): Workspace? = synchronized(draftLock) {
        val json = try { draftJson() } catch (_: IOException) { return null }
        memo?.takeIf { it.json == json }?.let { return it.workspace }
        val d = Codec.decode(json) as? Codec.Result.Ok ?: return null
        return loaded(json, d.workspace).let { (ws, notes) -> memo = Memo(json, ws, null, d.notes + notes); ws }
    }

    /**
     * A saved draft as it is used: built-in keyboards of an older version get the newer built-ins' toolbar (D50), and
     * built-ins older than the app's are refreshed, except those the person changed (D54, D57). One place, so editing
     * and showing a draft always see the same workspace.
     */
    private fun loaded(json: String, decoded: Workspace): Pair<Workspace, List<String>> {
        val (w0, more) = if (savedSchema(json) < 2) dev.mollikey.core.edit.BuiltInUpgrades.addToolbar(decoded, builtIn()) else decoded to emptyList()
        val newer = dev.mollikey.core.edit.BuiltInSync.isBehind(w0, builtIn())
        // Current built-ins: any difference is the person's (also hand edits in the JSON editor), so it is recorded.
        val ws = if (newer) {
            val keep = w0.editedBuiltIns.toSet() + dev.mollikey.core.templates.LatinShift.keepOnDraftUpgrade(w0)
            val synced = dev.mollikey.core.edit.BuiltInSync.sync(w0.copy(editedBuiltIns = keep.toList()), builtIn(), keep)
            if (w0.builtInVersion in 0..5) dev.mollikey.core.templates.LatinShift.discardUnusedLegacyActions(synced) else synced
        } else dev.mollikey.core.edit.BuiltInSync.record(w0, builtIn())
        return ws to (more + if (newer) listOf("The built-in keyboards were updated (your changes to them are kept).") else emptyList())
    }

    /** The schema version a draft was saved with, before any migration (1 when absent). */
    private fun savedSchema(json: String): Int = runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(json).let { it as kotlinx.serialization.json.JsonObject }["schemaVersion"]
            ?.let { (it as kotlinx.serialization.json.JsonPrimitive).content.toInt() } ?: 1
    }.getOrDefault(1)

    private fun stateOf(json: String): DraftState {
        val sourceDigest = Compiler.sha256(json)
        val m = memo?.takeIf { it.json == json && it.compiled != null } ?: if (
            json == builtInJson &&
            builtInWorkspace.schemaVersion >= 2 &&
            builtInWorkspace.editedBuiltIns.isEmpty()
        ) {
            Memo(json, builtInWorkspace, builtInCompiled, emptyList()).also { memo = it }
        } else when (val d = Codec.decode(json)) {
            is Codec.Result.Failure -> return DraftState(null, null, null, d.message, sourceDigest = sourceDigest)
            is Codec.Result.Ok -> {
                val (ws, said) = memo?.takeIf { it.json == json }?.let { it.workspace to it.notes } ?: loaded(json, d.workspace).let { it.first to d.notes + it.second }
                Memo(json, ws, Compiler.compile(ws), said).also { memo = it }
            }
        }
        return when (val c = m.compiled!!) {
            is CompileResult.Ok -> DraftState(m.workspace, c.bundle, c.report, notes = m.notes, sourceDigest = sourceDigest)
            is CompileResult.Rejected -> DraftState(m.workspace, null, c.report, notes = m.notes, sourceDigest = sourceDigest)
        }
    }

    override fun canUndo(): Boolean = synchronized(draftLock) { undoStack.isNotEmpty() }
    override fun canRedo(): Boolean = synchronized(draftLock) { redoStack.isNotEmpty() }

    override fun undo(): EditResult = withDraftLock { markDraft -> step(undoStack, undoLabels, redoStack, redoLabels, "Nothing to undo", markDraft) }
    override fun redo(): EditResult = withDraftLock { markDraft -> step(redoStack, redoLabels, undoStack, undoLabels, "Nothing to redo", markDraft) }

    /** Restore the draft on top of [from], keeping the current one on [to]; a restored draft is whatever it was then. */
    private fun step(
        from: ArrayDeque<String>,
        fromLabels: ArrayDeque<String>,
        to: ArrayDeque<String>,
        toLabels: ArrayDeque<String>,
        none: String,
        onDraftChanged: () -> Unit,
    ): EditResult {
        val json = from.lastOrNull() ?: return EditResult.Unavailable(none)
        val current = try { draftJson() } catch (_: IOException) { return EditResult.Unavailable(DRAFT_READ_FAILURE) }
        from.removeLast()
        val label = fromLabels.removeLastOrNull() ?: "the last change"
        return try {
            synchronized(draftFileLock) { store.saveDraft(json) }
            to.addLast(current); toLabels.addLast(label); onDraftChanged()
            EditResult.Applied(stateOf(json))
        } catch (_: IOException) {
            from.addLast(json)
            fromLabels.addLast(label)
            EditResult.Unavailable("Could not save this change. Try again.")
        }
    }

    /** Applies [change] to a readable draft; saves only if the result stays activatable. */
    private fun editWith(change: (Workspace) -> Pair<Workspace, String?>): EditResult = withDraftLock { markDraft ->
        editWithLocked(change, markDraft)
    }

    private fun editWithLocked(change: (Workspace) -> Pair<Workspace, String?>, onDraftChanged: () -> Unit): EditResult {
        val ws = draftWorkspace() ?: return EditResult.Unavailable("The draft can't be read; fix it in the JSON editor first")
        val (changed, created) = try {
            val (raw, id) = change(ws)
            dev.mollikey.core.edit.RowAlignmentEditing.afterEdit(ws, raw).workspace to id
        } catch (e: Refusal) { return EditResult.Unavailable(e.message ?: "Not possible") }
        // Which built-ins are now the person's own version (D57): kept when the app's built-ins are refreshed.
        val next = dev.mollikey.core.edit.BuiltInSync.record(changed, builtIn())
        return when (val c = Compiler.compile(next)) {
            is CompileResult.Rejected -> EditResult.Rejected(c.report)
            is CompileResult.Ok -> try {
                val json = Codec.encodeReadableDraft(next)
                    ?: return EditResult.Unavailable("This change would make the keyboard configuration too large to save")
                saveDraft(json, onDraftChanged = onDraftChanged)
                memo = Memo(json, next, c, emptyList())
                EditResult.Applied(DraftState(next, c.bundle, c.report, sourceDigest = Compiler.sha256(json)), created)
            } catch (_: IOException) {
                EditResult.Unavailable("Could not save this change. Try again.")
            }
        }
    }
}
