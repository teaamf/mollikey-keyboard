package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/**
 * D54, D57: built-ins come from the app, and the person may change them (D57: no copy needed). The draft remembers
 * which built-in objects were changed ([Workspace.editedBuiltIns]):
 * - when the app brings newer built-ins, only the unchanged ones are replaced (and missing ones come back); the
 *   person's changes stay;
 * - Restore original puts one object back as the app ships it (with any built-in parts it needs that are gone);
 * - Restore built-ins puts them all back.
 * Nothing that isn't a built-in is ever touched.
 */
object BuiltInSync {
    /** [ws] with [builtIn]'s objects in place, except those in [keep] ("KIND:id"); missing ones added; version recorded. */
    fun sync(ws: Workspace, builtIn: Workspace, keep: Set<String> = ws.editedBuiltIns.toSet()): Workspace {
        fun <T> put(kind: Kind, mine: List<T>, theirs: List<T>, id: (T) -> String): List<T> {
            val by = theirs.filter { "${kind.name}:${id(it)}" !in keep }.associateBy(id)
            val have = mine.map(id).toSet()
            return mine.map { by[id(it)] ?: it } + theirs.filter { id(it) !in have && "${kind.name}:${id(it)}" !in keep }
        }
        return ws.copy(
            keyboards = put(Kind.KEYBOARD, ws.keyboards, builtIn.keyboards) { it.id },
            groups = put(Kind.GROUP, ws.groups, builtIn.groups) { it.id },
            groupVariants = put(Kind.GROUP, ws.groupVariants, builtIn.groupVariants) { it.id },
            layouts = put(Kind.LAYOUT, ws.layouts, builtIn.layouts) { it.id },
            buttons = put(Kind.BUTTON, ws.buttons, builtIn.buttons) { it.id },
            effects = put(Kind.EFFECT, ws.effects, builtIn.effects) { it.id },
            states = put(Kind.STATE, ws.states, builtIn.states) { it.id },
            assets = put(Kind.ASSET, ws.assets, builtIn.assets) { it.id },
            feedbackProfiles = put(Kind.FEEDBACK_PROFILE, ws.feedbackProfiles, builtIn.feedbackProfiles) { it.id },
            styleProfiles = put(Kind.STYLE_PROFILE, ws.styleProfiles, builtIn.styleProfiles) { it.id },
            themes = put(Kind.THEME, ws.themes, builtIn.themes) { it.id },
            payloads = put(Kind.PAYLOAD, ws.payloads, builtIn.payloads) { it.id },
            deliveryPolicies = put(Kind.DELIVERY_POLICY, ws.deliveryPolicies, builtIn.deliveryPolicies) { it.id },
            languageProfiles = put(Kind.LANGUAGE_PROFILE, ws.languageProfiles, builtIn.languageProfiles) { it.id },
            writingSystems = put(Kind.WRITING_SYSTEM, ws.writingSystems, builtIn.writingSystems) { it.id },
            builtInVersion = builtIn.builtInVersion,
            editedBuiltIns = ws.editedBuiltIns.filter { it in keep },
        )
    }

    /** Every built-in back as the app ships it; nothing counts as changed any more. */
    fun restoreAll(ws: Workspace, builtIn: Workspace): Workspace {
        dev.mollikey.core.templates.LatinShift.checkRestore(ws, builtIn)
        return sync(ws, builtIn, keep = emptySet())
    }

    /**
     * [ref] back as the app ships it. Built-in parts it needs that are gone come back too; other built-in parts the
     * person changed stay as they are (each has its own Restore original).
     */
    fun restoreOriginal(ws: Workspace, builtIn: Workspace, ref: ObjectRef): Workspace {
        val theirs = References.objects(builtIn).toMap()
        if (ref !in theirs) throw Refusal("This isn't a built-in")
        val present = References.objects(ws).map { it.first }.toSet()
        // The object itself, and whatever built-in parts it needs that are missing (recursively).
        val bring = LinkedHashSet<ObjectRef>().apply { add(ref) }
        var frontier = listOf(ref)
        while (frontier.isNotEmpty()) {
            frontier = frontier.flatMap { r -> References.referencesOf(theirs.getValue(r)) }.filter { it in theirs && it !in present && bring.add(it) }
        }
        dev.mollikey.core.templates.LatinShift.checkRestore(ws, builtIn, bring)
        val names = bring.map { "${it.kind.name}:${it.id}" }.toSet()
        val keep = (References.objects(builtIn).map { "${it.first.kind.name}:${it.first.id}" }.toSet() - names)
        // Sync only what is brought; everything else stays as it is (kept), including unchanged built-ins.
        val synced = sync(ws, builtIn, keep = keep)
        return synced.copy(builtInVersion = ws.builtInVersion, editedBuiltIns = ws.editedBuiltIns.filter { it !in names })
    }

    /**
     * Which built-in objects [after] changed compared with the app's ([builtIn]): added to the record when they differ
     * from the app's, removed when they are back to it. Called on every edit.
     */
    fun record(after: Workspace, builtIn: Workspace): Workspace {
        val theirs = References.objects(builtIn).associate { (r, o) -> "${r.kind.name}:${r.id}" to o }
        val mine = References.objects(after).associate { (r, o) -> "${r.kind.name}:${r.id}" to o }
        val changed = theirs.keys.filter { k -> mine[k] != theirs[k] }.toSet()
        val now = (after.editedBuiltIns.toSet() + changed).filter { it in changed }.sorted()
        return if (now == after.editedBuiltIns) after else after.copy(editedBuiltIns = now)
    }

    /** [ws]'s changed built-ins ([Workspace.editedBuiltIns]) as references; unreadable entries are skipped. */
    fun edited(ws: Workspace): Set<ObjectRef> = ws.editedBuiltIns.mapNotNull { s ->
        s.indexOf(':').takeIf { it > 0 }?.let { i -> runCatching { ObjectRef(Kind.valueOf(s.substring(0, i)), s.substring(i + 1)) }.getOrNull() }
    }.toSet()

    /** Whether [ws] holds built-ins older than [builtIn]'s. */
    fun isBehind(ws: Workspace, builtIn: Workspace) = ws.builtInVersion < builtIn.builtInVersion
}
