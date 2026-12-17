package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/** The four looks a StyleProfile holds: the normal look and the transient interaction looks drawn on top of it. */
enum class StyleLook { NORMAL, PRESSED, SELECTED, DISABLED }

/** The five references a Theme holds: surfaces (keyboard, group, popup), keys (button) and the candidate bar. */
enum class ThemeSlot { KEYBOARD, GROUP, BUTTON, POPUP, CANDIDATE }

/** One place that refers to a StyleProfile, so "Create independent copy" can repoint exactly that place. */
sealed class StyleUser {
    data class OfButton(val buttonId: String) : StyleUser()
    data class OfGroup(val groupId: String) : StyleUser()
    data class OfTheme(val themeId: String, val slot: ThemeSlot) : StyleUser()
}

/** Who uses a StyleProfile: direct users, and the keyboards that reach it (the export closure, D34). */
data class StyleUsage(val buttons: List<String>, val groups: List<String>, val themes: List<Pair<String, ThemeSlot>>, val keyboards: List<String>) {
    val directUsers get() = buttons.size + groups.size + themes.size
}

/**
 * Shared style objects (visual editor, Theme/Style slice, D37). Ownership is strict:
 * - A **StyleProfile** is the reusable base. Editing it edits it everywhere it is used; usage is shown first.
 * - A **Theme** only holds references to profiles (keyboard, group, popup surfaces; keys; candidates). Changing a
 *   reference never changes the profile, and choosing another theme for a keyboard never changes either theme.
 * - A **style override** (keyboard, group, button, state variant) is a sparse local exception. It never edits a
 *   profile, and a profile is never cloned implicitly.
 * - **Create independent copy** copies a profile (or theme) and repoints one user to the copy; the copy shares
 *   nothing with the original afterwards.
 * Profiles keep their looks apart: setting the pressed look never touches the normal look.
 */
object StyleEditing {
    // --- StyleProfile ------------------------------------------------------------------------------------------------

    /** A new, empty profile: everything is inherited until a property is set. */
    fun createStyleProfile(ws: Workspace, name: String): Pair<Workspace, String> {
        if (name.isBlank()) throw Refusal("A style needs a name")
        val id = freeId("style-" + slug(name), ws.styleProfiles.map { it.id })
        return ws.copy(styleProfiles = ws.styleProfiles + StyleProfile(id, name = name.trim())) to id
    }

    fun renameStyleProfile(ws: Workspace, profileId: String, name: String): Workspace {
        if (name.isBlank()) throw Refusal("A style needs a name")
        return updateProfile(ws, profileId) { it.copy(name = name.trim()) }
    }

    /**
     * Edit the shared profile's [look]: every user changes. [props] replaces that look only (sparse; empty means
     * "nothing set here"). The other looks are untouched, so a pressed look is never baked into the normal one.
     */
    fun setStyleProfileLook(ws: Workspace, profileId: String, look: StyleLook, props: StyleProperties): Workspace {
        val set = props.takeIf { it != StyleProperties() }
        return updateProfile(ws, profileId) {
            when (look) {
                StyleLook.NORMAL -> it.copy(normal = props)
                StyleLook.PRESSED -> it.copy(pressed = set)
                StyleLook.SELECTED -> it.copy(selected = set)
                StyleLook.DISABLED -> it.copy(disabled = set)
            }
        }
    }

    /** A copy of [profileId] under a new id; nothing refers to it yet. */
    fun copyStyleProfile(ws: Workspace, profileId: String, name: String? = null): Pair<Workspace, String> {
        val p = profile(ws, profileId)
        val newName = name?.takeIf { it.isNotBlank() } ?: "${p.name ?: p.id} (copy)"
        val id = freeId("style-" + slug(newName), ws.styleProfiles.map { it.id })
        return ws.copy(styleProfiles = ws.styleProfiles + p.copy(id = id, name = newName)) to id
    }

    /**
     * "Create independent copy" for one user: copy the profile it uses and point only that user at the copy. Later
     * edits to either profile no longer affect the other.
     */
    fun detachStyle(ws: Workspace, user: StyleUser): Pair<Workspace, String> {
        val current = profileOf(ws, user) ?: throw Refusal("This doesn't use a style yet; choose one first")
        val (copied, id) = copyStyleProfile(ws, current)
        return assign(copied, user, id) to id
    }

    /** Who uses [profileId]. */
    fun usage(ws: Workspace, profileId: String, keyboardUsage: Map<ObjectRef, List<String>> = KeyboardEditing.usage(ws)) = StyleUsage(
        buttons = ws.buttons.filter { it.styleProfileId == profileId }.map { it.id },
        groups = ws.groups.filter { it.styleProfileId == profileId }.map { it.id },
        themes = ws.themes.flatMap { t -> ThemeSlot.entries.filter { slotOf(t, it) == profileId }.map { t.id to it } },
        keyboards = keyboardUsage[ObjectRef(Kind.STYLE_PROFILE, profileId)].orEmpty(),
    )

    // --- Theme --------------------------------------------------------------------------------------------------------

    /** A new theme referring to no styles (the built-in defaults apply until slots are chosen). */
    fun createTheme(ws: Workspace, name: String): Pair<Workspace, String> {
        if (name.isBlank()) throw Refusal("A theme needs a name")
        val id = freeId("theme-" + slug(name), ws.themes.map { it.id })
        return ws.copy(themes = ws.themes + Theme(id, name = name.trim())) to id
    }

    fun renameTheme(ws: Workspace, themeId: String, name: String): Workspace {
        if (name.isBlank()) throw Refusal("A theme needs a name")
        return updateTheme(ws, themeId) { it.copy(name = name.trim()) }
    }

    /** Point one of the theme's slots at a profile (or none). Changes the reference only, never the profile. */
    fun setThemeStyle(ws: Workspace, themeId: String, slot: ThemeSlot, profileId: String?): Workspace {
        profileId?.let { profile(ws, it) }
        return assign(ws, StyleUser.OfTheme(themeId, slot), profileId)
    }

    /** A copy of the theme with the same references (the profiles themselves stay shared). */
    fun copyTheme(ws: Workspace, themeId: String): Pair<Workspace, String> {
        val t = theme(ws, themeId)
        val name = "${t.name ?: t.id} (copy)"
        val id = freeId("theme-" + slug(name), ws.themes.map { it.id })
        return ws.copy(themes = ws.themes + t.copy(id = id, name = name)) to id
    }

    // --- Group and keyboard style (keys in them; surfaces come from the theme, D37) ------------------------------------

    fun setGroupStyleProfile(ws: Workspace, groupId: String, profileId: String?): Workspace {
        profileId?.let { profile(ws, it) }
        return assign(ws, StyleUser.OfGroup(groupId), profileId)
    }

    /** A sparse override for the keys of this group; it never edits a profile. Empty removes it. */
    fun setGroupStyleOverride(ws: Workspace, groupId: String, override: StyleProperties?): Workspace =
        updateGroup(ws, groupId) { it.copy(styleOverride = override?.takeIf { o -> o != StyleProperties() }) }

    /** A sparse override for every key of this keyboard; it never edits its theme or a profile. Empty removes it. */
    fun setKeyboardStyleOverride(ws: Workspace, keyboardId: String, override: StyleProperties?): Workspace {
        if (ws.keyboards.none { it.id == keyboardId }) throw Refusal("There is no keyboard '$keyboardId'")
        return ws.copy(keyboards = ws.keyboards.map { if (it.id == keyboardId) it.copy(styleOverride = override?.takeIf { o -> o != StyleProperties() }) else it })
    }

    // --- helpers -------------------------------------------------------------------------------------------------------

    fun slotOf(t: Theme, slot: ThemeSlot): String? = when (slot) {
        ThemeSlot.KEYBOARD -> t.keyboardStyleId
        ThemeSlot.GROUP -> t.groupStyleId
        ThemeSlot.BUTTON -> t.buttonStyleId
        ThemeSlot.POPUP -> t.popupStyleId
        ThemeSlot.CANDIDATE -> t.candidateStyleId
    }

    private fun profileOf(ws: Workspace, user: StyleUser): String? = when (user) {
        is StyleUser.OfButton -> button(ws, user.buttonId).styleProfileId
        is StyleUser.OfGroup -> group(ws, user.groupId).styleProfileId
        is StyleUser.OfTheme -> slotOf(theme(ws, user.themeId), user.slot)
    }

    private fun assign(ws: Workspace, user: StyleUser, profileId: String?): Workspace = when (user) {
        is StyleUser.OfButton -> { button(ws, user.buttonId); ws.copy(buttons = ws.buttons.map { if (it.id == user.buttonId) it.copy(styleProfileId = profileId) else it }) }
        is StyleUser.OfGroup -> updateGroup(ws, user.groupId) { it.copy(styleProfileId = profileId) }
        is StyleUser.OfTheme -> updateTheme(ws, user.themeId) {
            when (user.slot) {
                ThemeSlot.KEYBOARD -> it.copy(keyboardStyleId = profileId)
                ThemeSlot.GROUP -> it.copy(groupStyleId = profileId)
                ThemeSlot.BUTTON -> it.copy(buttonStyleId = profileId)
                ThemeSlot.POPUP -> it.copy(popupStyleId = profileId)
                ThemeSlot.CANDIDATE -> it.copy(candidateStyleId = profileId)
            }
        }
    }

    private fun profile(ws: Workspace, id: String) = ws.styleProfiles.firstOrNull { it.id == id } ?: throw Refusal("There is no style '$id'")
    private fun theme(ws: Workspace, id: String) = ws.themes.firstOrNull { it.id == id } ?: throw Refusal("There is no theme '$id'")
    private fun button(ws: Workspace, id: String) = ws.buttons.firstOrNull { it.id == id } ?: throw Refusal("There is no key '$id'")
    private fun group(ws: Workspace, id: String) = ws.groups.firstOrNull { it.id == id } ?: throw Refusal("There is no group '$id'")

    private fun updateProfile(ws: Workspace, id: String, change: (StyleProfile) -> StyleProfile): Workspace {
        profile(ws, id); return ws.copy(styleProfiles = ws.styleProfiles.map { if (it.id == id) change(it) else it })
    }
    private fun updateTheme(ws: Workspace, id: String, change: (Theme) -> Theme): Workspace {
        theme(ws, id); return ws.copy(themes = ws.themes.map { if (it.id == id) change(it) else it })
    }
    private fun updateGroup(ws: Workspace, id: String, change: (Group) -> Group): Workspace {
        group(ws, id); return ws.copy(groups = ws.groups.map { if (it.id == id) change(it) else it })
    }

    private fun slug(s: String) = s.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }.joinToString("")
        .replace(Regex("-+"), "-").trim('-').ifEmpty { "custom" }.take(48)

    private fun freeId(base: String, taken: List<String>) =
        generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
}
