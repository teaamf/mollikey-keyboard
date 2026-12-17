package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/** One place that refers to a FeedbackProfile, so "Create independent copy" can repoint exactly that place. */
sealed class FeedbackUser {
    data class OfKeyboard(val keyboardId: String) : FeedbackUser()
    data class OfGroup(val groupId: String) : FeedbackUser()
    data class OfButton(val buttonId: String) : FeedbackUser()
}

/** Who uses a FeedbackProfile directly, and the keyboards that reach it (the export closure, D34). */
data class FeedbackUsage(val keyboardsDirect: List<String>, val groups: List<String>, val buttons: List<String>, val keyboards: List<String>)

/**
 * Shared feedback (visual editor, Feedback slice, D38). The same ownership as styles (D37):
 * - A **FeedbackProfile** is the reusable definition of *how* a key responds (visual, haptic, audio, spoken).
 *   Editing it edits it for every user; usage is shown first.
 * - Keyboard → Group → Button each refer to a profile, and Group and Button may add a **sparse override** that sets
 *   only the channels it names; it never edits a profile and never copies inherited values.
 * - **Create independent copy** copies the profile and repoints one user; the copy is linked to nothing.
 * Feedback never decides *what* a key does or whether its Effect succeeded (see `KeyboardSession.pressFeedback`).
 */
object FeedbackEditing {
    fun createFeedbackProfile(ws: Workspace, name: String): Pair<Workspace, String> {
        if (name.isBlank()) throw Refusal("Feedback needs a name")
        val id = freeId("feedback-" + slug(name), ws.feedbackProfiles.map { it.id })
        return ws.copy(feedbackProfiles = ws.feedbackProfiles + FeedbackProfile(id, name = name.trim())) to id
    }

    fun renameFeedbackProfile(ws: Workspace, profileId: String, name: String): Workspace {
        if (name.isBlank()) throw Refusal("Feedback needs a name")
        return updateProfile(ws, profileId) { it.copy(name = name.trim()) }
    }

    /** "Edit shared feedback": the profile's settings for every user. Unset fields are inherited from further up. */
    fun setFeedbackProfileSettings(ws: Workspace, profileId: String, settings: FeedbackProfile): Workspace =
        updateProfile(ws, profileId) { settings.copy(id = it.id, name = it.name, systemClick = settings.systemClick?.takeIf { c -> c }) }

    fun copyFeedbackProfile(ws: Workspace, profileId: String): Pair<Workspace, String> {
        val p = profile(ws, profileId)
        val name = "${p.name ?: p.id} (copy)"
        val id = freeId("feedback-" + slug(name), ws.feedbackProfiles.map { it.id })
        return ws.copy(feedbackProfiles = ws.feedbackProfiles + p.copy(id = id, name = name)) to id
    }

    /** "Create independent copy" for one user: copy the profile it uses and point only that user at the copy. */
    fun detachFeedback(ws: Workspace, user: FeedbackUser): Pair<Workspace, String> {
        val current = profileOf(ws, user) ?: throw Refusal("This doesn't use a feedback profile yet; choose one first")
        val (copied, id) = copyFeedbackProfile(ws, current)
        return assign(copied, user, id) to id
    }

    /** Which profile a keyboard, group or key refers to (or none). Changes the reference only. */
    fun setFeedbackProfile(ws: Workspace, user: FeedbackUser, profileId: String?): Workspace {
        profileId?.let { profile(ws, it) }
        return assign(ws, user, profileId)
    }

    /** A sparse override for the keys of one group: only the channels set here; null removes it. */
    fun setGroupFeedbackOverride(ws: Workspace, groupId: String, override: FeedbackProfile?): Workspace {
        if (ws.groups.none { it.id == groupId }) throw Refusal("There is no group '$groupId'")
        val sparse = override?.copy(id = "", name = null, systemClick = override.systemClick?.takeIf { it })?.takeIf { it != FeedbackProfile() }
        return ws.copy(groups = ws.groups.map { if (it.id == groupId) it.copy(feedbackOverride = sparse) else it })
    }

    fun usage(ws: Workspace, profileId: String, keyboardUsage: Map<ObjectRef, List<String>> = KeyboardEditing.usage(ws)) = FeedbackUsage(
        keyboardsDirect = ws.keyboards.filter { it.feedbackProfileId == profileId }.map { it.id },
        groups = ws.groups.filter { it.feedbackProfileId == profileId }.map { it.id },
        buttons = ws.buttons.filter { it.feedbackProfileId == profileId }.map { it.id },
        keyboards = keyboardUsage[ObjectRef(Kind.FEEDBACK_PROFILE, profileId)].orEmpty(),
    )

    // --- helpers -------------------------------------------------------------------------------------------------------

    private fun profileOf(ws: Workspace, user: FeedbackUser): String? = when (user) {
        is FeedbackUser.OfKeyboard -> (ws.keyboards.firstOrNull { it.id == user.keyboardId } ?: throw Refusal("There is no keyboard '${user.keyboardId}'")).feedbackProfileId
        is FeedbackUser.OfGroup -> (ws.groups.firstOrNull { it.id == user.groupId } ?: throw Refusal("There is no group '${user.groupId}'")).feedbackProfileId
        is FeedbackUser.OfButton -> (ws.buttons.firstOrNull { it.id == user.buttonId } ?: throw Refusal("There is no key '${user.buttonId}'")).feedbackProfileId
    }

    private fun assign(ws: Workspace, user: FeedbackUser, profileId: String?): Workspace {
        profileOf(ws, user)  // refuses unknown users
        return when (user) {
            is FeedbackUser.OfKeyboard -> ws.copy(keyboards = ws.keyboards.map { if (it.id == user.keyboardId) it.copy(feedbackProfileId = profileId) else it })
            is FeedbackUser.OfGroup -> ws.copy(groups = ws.groups.map { if (it.id == user.groupId) it.copy(feedbackProfileId = profileId) else it })
            is FeedbackUser.OfButton -> ws.copy(buttons = ws.buttons.map { if (it.id == user.buttonId) it.copy(feedbackProfileId = profileId) else it })
        }
    }

    private fun profile(ws: Workspace, id: String) = ws.feedbackProfiles.firstOrNull { it.id == id } ?: throw Refusal("There is no feedback profile '$id'")

    private fun updateProfile(ws: Workspace, id: String, change: (FeedbackProfile) -> FeedbackProfile): Workspace {
        profile(ws, id); return ws.copy(feedbackProfiles = ws.feedbackProfiles.map { if (it.id == id) change(it) else it })
    }

    private fun slug(s: String) = s.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }.joinToString("")
        .replace(Regex("-+"), "-").trim('-').ifEmpty { "custom" }.take(48)

    private fun freeId(base: String, taken: List<String>) =
        generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
}
