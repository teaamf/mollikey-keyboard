package dev.mollikey.core.edit

import dev.mollikey.core.assets.AssetIngest
import dev.mollikey.core.model.*

/** Who refers to an asset (keys, actions, phrases, feedback, groups) and the keyboards that reach it. */
data class AssetUsage(val users: List<ObjectRef>, val keyboards: List<String>, val app: Boolean = false) {
    fun describe(): String {
        if (users.isEmpty() && !app) return "Not used"
        fun n(k: Kind, one: String, many: String) = users.count { it.kind == k }.takeIf { it > 0 }?.let { "$it ${if (it == 1) one else many}" }
        val parts = listOfNotNull("the app".takeIf { app }, n(Kind.BUTTON, "key", "keys"), n(Kind.EFFECT, "action", "actions"), n(Kind.PAYLOAD, "phrase", "phrases"),
            n(Kind.FEEDBACK_PROFILE, "feedback profile", "feedback profiles"), n(Kind.GROUP, "group", "groups"))
        return "used by " + (if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + " and " + parts.last())
    }
}

/**
 * Assets as metadata (D40): an Asset names stored content (built in, or a MolliKey-owned user file with its digest);
 * the bytes never enter the configuration. Presentation decides how content is shown; transforming content means a new
 * asset. Editing follows the shared-object rules: rename edits the one record; "Replace shared file" changes every
 * user (usage shown first); "Create independent copy" makes a separate asset and file; deleting is refused while
 * anything refers to the asset. Which asset a key shows and which an action delivers are separate references.
 * These are the pure workspace steps; the configuration service writes and deletes the files around them.
 */
object AssetEditing {
    fun add(ws: Workspace, name: String, kind: AssetIngest.Kind, path: String, sha256: String, size: Long): Pair<Workspace, String> {
        if (name.isBlank()) throw Refusal("An asset needs a name")
        val id = freeId("asset-" + slug(name), ws.assets.map { it.id })
        return ws.copy(assets = ws.assets + Asset(id, kind.type, kind.mimeType, path, name = name.trim(), sha256 = sha256, size = size)) to id
    }

    fun rename(ws: Workspace, id: String, name: String): Workspace {
        if (name.isBlank()) throw Refusal("An asset needs a name")
        return update(ws, id) { it.copy(name = name.trim()) }
    }

    /** New content for a shared asset: every user changes. The type can't change (a sound stays a sound). */
    fun replaceFile(ws: Workspace, id: String, kind: AssetIngest.Kind, path: String, sha256: String, size: Long): Workspace {
        val a = asset(ws, id)
        if (a.type != kind.type && !(a.type == AssetType.ICON && kind.type == AssetType.IMAGE))
            throw Refusal("'${a.name ?: a.id}' is ${a.type.name.lowercase()}; it can't be replaced by ${kind.type.name.lowercase()}")
        return update(ws, id) { it.copy(mimeType = kind.mimeType, path = path, sha256 = sha256, size = size) }
    }

    /** A separate asset with the same content in its own file at [newPath] (the service copies the bytes). */
    fun copy(ws: Workspace, id: String, newPath: String): Pair<Workspace, String> {
        val a = asset(ws, id)
        val name = "${a.name ?: a.id} (copy)"
        val newId = freeId("asset-" + slug(name), ws.assets.map { it.id })
        return ws.copy(assets = ws.assets + a.copy(id = newId, name = name, path = newPath)) to newId
    }

    /** Refused while anything refers to it; then the record goes (the service deletes an owned file). */
    fun delete(ws: Workspace, id: String): Workspace {
        val a = asset(ws, id)
        val u = usage(ws, id, emptyMap())
        if (u.app || u.users.isNotEmpty()) throw Refusal("Can't delete '${a.name ?: a.id}': ${u.describe()}")
        return ws.copy(assets = ws.assets.filter { it.id != id })
    }

    fun usage(ws: Workspace, id: String, keyboardUsage: Map<ObjectRef, List<String>> = KeyboardEditing.usage(ws)): AssetUsage {
        val ref = ObjectRef(Kind.ASSET, id)
        val users = References.objects(ws).filter { (r, obj) -> r.kind != Kind.ASSET && ref in References.referencesOf(obj) }.map { it.first }
        return AssetUsage(users, keyboardUsage[ref].orEmpty(), ref in References.referencesOf(ws.app))
    }

    private fun asset(ws: Workspace, id: String) = ws.assets.firstOrNull { it.id == id } ?: throw Refusal("There is no asset '$id'")
    private fun update(ws: Workspace, id: String, change: (Asset) -> Asset): Workspace { asset(ws, id); return ws.copy(assets = ws.assets.map { if (it.id == id) change(it) else it }) }
    private fun slug(s: String) = s.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }.joinToString("").replace(Regex("-+"), "-").trim('-').ifEmpty { "file" }.take(48)
    private fun freeId(base: String, taken: List<String>) = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
}
