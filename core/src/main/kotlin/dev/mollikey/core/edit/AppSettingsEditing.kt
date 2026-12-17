package dev.mollikey.core.edit

import dev.mollikey.core.model.FeedbackProfile
import dev.mollikey.core.model.InteractionTiming
import dev.mollikey.core.model.Workspace

/**
 * D62: the app level of the cascades, and row height for a keyboard or group. Everything is sparse: null removes a
 * setting so the level below the app's (the built-in default) or above the keyboard's/group's (the app) applies again.
 * Validation (VAL-032) refuses heights outside what a person can use.
 */
object AppSettingsEditing {
    fun setAppKeyHeight(ws: Workspace, dp: Float?): Workspace = ws.copy(app = ws.app.copy(keyHeightDp = dp))

    /** D67: capitals where a sentence starts, on or off (null: the default, off). */
    fun setAppAutoCapitalize(ws: Workspace, on: Boolean?): Workspace = ws.copy(app = ws.app.copy(autoCapitalize = on))

    /** G10: double-space inserts a period, on or off (null: off, opt-in). */
    fun setAppDoubleSpacePeriod(ws: Workspace, on: Boolean?): Workspace = ws.copy(app = ws.app.copy(doubleSpacePeriod = on))

    /** D66: the pressed key's preview, on or off (null: the default, off). */
    fun setAppKeyPreview(ws: Workspace, on: Boolean?): Workspace = ws.copy(app = ws.app.copy(keyPreview = on))

    /** D65: space between keys for every layout that doesn't set its own gaps. */
    fun setAppKeySpacing(ws: Workspace, dp: Float?): Workspace = ws.copy(app = ws.app.copy(keySpacingDp = dp))

    fun setKeyboardKeyHeight(ws: Workspace, keyboardId: String, dp: Float?): Workspace {
        if (ws.keyboards.none { it.id == keyboardId }) throw Refusal("There is no keyboard '$keyboardId'")
        return ws.copy(keyboards = ws.keyboards.map { if (it.id == keyboardId) it.copy(keyHeightDp = dp) else it })
    }

    fun setGroupKeyHeight(ws: Workspace, groupId: String, dp: Float?): Workspace {
        if (ws.groups.none { it.id == groupId }) throw Refusal("There is no group '$groupId'")
        return ws.copy(groups = ws.groups.map { if (it.id == groupId) it.copy(keyHeightDp = dp) else it })
    }

    /** Feedback for every keyboard: only the channels set here count; an empty one is removed. */
    fun setAppFeedback(ws: Workspace, feedback: FeedbackProfile?): Workspace {
        val sparse = feedback?.copy(id = "", name = null, systemClick = feedback.systemClick?.takeIf { it })?.takeIf { it != FeedbackProfile() }
        return ws.copy(app = ws.app.copy(feedback = sparse))
    }

    /** Timing for every keyboard: only the fields set here count; an empty one is removed. */
    fun setAppInteraction(ws: Workspace, timing: InteractionTiming?): Workspace =
        ws.copy(app = ws.app.copy(interaction = timing?.takeIf { it != InteractionTiming() }))
}
