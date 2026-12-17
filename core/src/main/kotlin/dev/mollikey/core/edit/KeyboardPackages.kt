package dev.mollikey.core.edit

import dev.mollikey.core.model.*
import dev.mollikey.core.validation.Validator
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonObject

/**
 * A single keyboard with the transitive closure of everything it needs (FEATURES §60, D34): nothing that merely
 * depends on it (other keyboards sharing its groups) and nothing it doesn't reach.
 */
@Serializable
data class KeyboardPackage(
    /** Required, never defaulted: a file without it is not a package (the encoder omits default values). */
    val format: String,
    val version: Int,
    val keyboardId: String,
    val workspace: Workspace,
    /** Things the package cannot carry, such as asset files outside the built-in store. Shown to the user. */
    val notes: List<String> = emptyList(),
) {
    companion object {
        const val FORMAT = "mollikey.keyboard-package"
        const val VERSION = 1
    }
}

/** The outcome of an import: the merged workspace, what was renamed, and what was reused unchanged. */
data class PackageImport(
    val workspace: Workspace,
    /** The imported keyboard's id in [workspace]; different from the package's when it had to be renamed. */
    val keyboardId: String,
    val renamed: Map<ObjectRef, String>,
    val reused: Set<ObjectRef>,
    val added: Int,
)

object KeyboardPackages {
    fun encode(p: KeyboardPackage): String = Codec.json.encodeToString(KeyboardPackage.serializer(), p)

    /** Parse with the same bounds as configuration (SEC-003); null with a reason when unreadable. */
    fun decode(text: String): Pair<KeyboardPackage?, String?> {
        if (text.toByteArray(Charsets.UTF_8).size > Codec.MAX_JSON_BYTES) return null to "The package is larger than ${Codec.MAX_JSON_BYTES / 1024} KB"
        val p = try {
            val decoded = Codec.json.decodeFromString(KeyboardPackage.serializer(), text)
            if (Codec.objectCount(decoded.workspace) > Codec.MAX_OBJECTS) return null to "The package has too many objects"
            val workspace = Codec.withLegacySchemaIfOmitted(decoded.workspace) {
                Codec.json.parseToJsonElement(text).jsonObject.getValue("workspace")
            }
            decoded.copy(workspace = workspace)
        } catch (_: kotlinx.serialization.SerializationException) {
            return null to "Not a readable keyboard package: the file format could not be read."
        } catch (_: IllegalArgumentException) {
            return null to "Not a readable keyboard package: a setting in the package has an invalid value."
        }
        if (p.workspace.schemaVersion > Workspace.CURRENT_SCHEMA) return null to "The package uses a newer configuration schema"
        return when (val upgraded = Codec.upgrade(p.workspace)) {
            is Codec.Result.Ok -> p.copy(workspace = upgraded.workspace) to null
            is Codec.Result.Failure -> null to upgraded.message
        }
    }

    /** The keyboard [keyboardId] of [ws] and everything it transitively references, in workspace order. */
    fun export(ws: Workspace, keyboardId: String): KeyboardPackage? {
        if (ws.keyboards.none { it.id == keyboardId }) return null
        val index = References.objects(ws).groupBy({ it.first }, { it.second })
        val needed = LinkedHashSet<ObjectRef>()
        val queue = ArrayDeque(listOf(ObjectRef(Kind.KEYBOARD, keyboardId)))
        while (queue.isNotEmpty()) {
            val ref = queue.removeFirst()
            if (!needed.add(ref)) continue
            index[ref].orEmpty().forEach { obj ->
                queue += References.referencesOf(obj).filterNot { it.kind == Kind.KEYBOARD && it.id != keyboardId }
            }
        }
        val closure = filter(ws, needed)
        val notes = closure.assets.filterNot { it.path.startsWith("builtin/") || it.isUserFile }
            .map { "Asset '${it.id}' refers to a file on this device (${it.path}); the file itself is not included." }
        return KeyboardPackage(KeyboardPackage.FORMAT, KeyboardPackage.VERSION, keyboardId, closure.copy(schemaVersion = ws.schemaVersion), notes)
    }

    /** Problems that make a package unusable before any merging: wrong format, not self-contained, not one keyboard. */
    fun check(p: KeyboardPackage): List<String> {
        val problems = mutableListOf<String>()
        if (p.format != KeyboardPackage.FORMAT) problems += "Not a MolliKey keyboard package"
        if (p.version > KeyboardPackage.VERSION) problems += "Made by a newer MolliKey (package version ${p.version})"
        if (p.workspace.keyboards.map { it.id } != listOf(p.keyboardId)) problems += "A package must contain exactly its one keyboard"
        val report = Validator.validate(p.workspace)
        report.errors.filter { it.rule == "VAL-002" }.forEach { problems += "Not self-contained: ${it.where}: ${it.message}" }
        return problems
    }

    /**
     * Merge [p] into [target] (D34):
     * - same id and same object (after its references are mapped): reused, not added again;
     * - same id and a different object: renamed to a fresh id, with every reference rewritten;
     * - different ids with identical content: both kept; merging is never automatic.
     * Existing objects are never modified. [renameAll] renames every package object whether or not it collides (used
     * with an empty target to prove the rewrite is exhaustive: any reference left unrenamed then dangles).
     */
    fun merge(target: Workspace, p: KeyboardPackage, renameAll: Boolean = false): PackageImport {
        val existing = References.objects(target).associate { it.first to it.second }
        val incoming = References.objects(p.workspace)
        val taken = HashMap<Kind, MutableSet<String>>()
        (existing.keys + incoming.map { it.first }).forEach { taken.getOrPut(it.kind) { mutableSetOf() } += it.id }
        val renamed = LinkedHashMap<ObjectRef, String>()
        val refs = References.Mapper { kind, id -> renamed[ObjectRef(kind, id)] ?: id }
        fun fresh(ref: ObjectRef): String {
            val used = taken.getOrPut(ref.kind) { mutableSetOf() }
            val base = ref.id.take(58)
            return generateSequence(2) { it + 1 }.map { "$base-$it" }.first { it !in used }.also { used += it }
        }
        // Renaming only grows, so this reaches a fixed point: an object reused in one pass may need renaming in a later
        // one when something it references was renamed meanwhile.
        if (renameAll) incoming.forEach { (ref, _) -> renamed[ref] = fresh(ref) }
        else do {
            var changed = false
            for ((ref, obj) in incoming) {
                if (ref in renamed) continue
                val other = existing[ref] ?: continue
                if (References.rewriteObject(obj, References.identity, refs) != other) { renamed[ref] = fresh(ref); changed = true }
            }
        } while (changed)
        val reused = incoming.map { it.first }.filter { it in existing && it !in renamed }.toSet()
        val additions = filter(p.workspace, incoming.map { it.first }.filterNot { it in reused }.toSet())
        val mapped = References.rewrite(additions, refs, refs)
        val merged = target.copy(
            keyboards = target.keyboards + mapped.keyboards, groups = target.groups + mapped.groups,
            groupVariants = target.groupVariants + mapped.groupVariants, layouts = target.layouts + mapped.layouts,
            buttons = target.buttons + mapped.buttons, effects = target.effects + mapped.effects, states = target.states + mapped.states,
            assets = target.assets + mapped.assets, feedbackProfiles = target.feedbackProfiles + mapped.feedbackProfiles,
            styleProfiles = target.styleProfiles + mapped.styleProfiles, themes = target.themes + mapped.themes,
            payloads = target.payloads + mapped.payloads, deliveryPolicies = target.deliveryPolicies + mapped.deliveryPolicies,
            languageProfiles = target.languageProfiles + mapped.languageProfiles, writingSystems = target.writingSystems + mapped.writingSystems,
        )
        val keyboardId = renamed[ObjectRef(Kind.KEYBOARD, p.keyboardId)] ?: p.keyboardId
        return PackageImport(merged, keyboardId, renamed, reused, References.objects(additions).size)
    }

    /** Only the objects of [ws] named in [keep], in their original order. */
    private fun filter(ws: Workspace, keep: Set<ObjectRef>): Workspace {
        fun ok(kind: Kind, id: String) = ObjectRef(kind, id) in keep
        return Workspace(
            schemaVersion = ws.schemaVersion,
            keyboards = ws.keyboards.filter { ok(Kind.KEYBOARD, it.id) }, groups = ws.groups.filter { ok(Kind.GROUP, it.id) },
            groupVariants = ws.groupVariants.filter { ok(Kind.GROUP, it.id) }, layouts = ws.layouts.filter { ok(Kind.LAYOUT, it.id) },
            buttons = ws.buttons.filter { ok(Kind.BUTTON, it.id) }, effects = ws.effects.filter { ok(Kind.EFFECT, it.id) },
            states = ws.states.filter { ok(Kind.STATE, it.id) }, assets = ws.assets.filter { ok(Kind.ASSET, it.id) },
            feedbackProfiles = ws.feedbackProfiles.filter { ok(Kind.FEEDBACK_PROFILE, it.id) },
            styleProfiles = ws.styleProfiles.filter { ok(Kind.STYLE_PROFILE, it.id) }, themes = ws.themes.filter { ok(Kind.THEME, it.id) },
            payloads = ws.payloads.filter { ok(Kind.PAYLOAD, it.id) }, deliveryPolicies = ws.deliveryPolicies.filter { ok(Kind.DELIVERY_POLICY, it.id) },
            languageProfiles = ws.languageProfiles.filter { ok(Kind.LANGUAGE_PROFILE, it.id) },
            writingSystems = ws.writingSystems.filter { ok(Kind.WRITING_SYSTEM, it.id) },
        )
    }
}
