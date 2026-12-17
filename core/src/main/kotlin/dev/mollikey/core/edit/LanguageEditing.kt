package dev.mollikey.core.edit

import dev.mollikey.core.model.*

/** Who uses a LanguageProfile: keyboards starting with it, Effects switching to it, and keyboards reaching it. */
data class LanguageUsage(val keyboardsDirect: List<String>, val switchEffects: List<String>, val keyboards: List<String>)

/**
 * Language, writing system, layout and input method are independent (visual editor, Language slice, D39):
 * - A **LanguageProfile** names a language (a BCP 47 tag), the writing systems it uses (the first decides text
 *   direction) and which input method engine interprets input tokens. It owns no keys, rows or layouts.
 * - A **WritingSystem** is semantic: a script and a text direction. Text direction is not layout direction (a
 *   Layout's own `horizontalDirection`) and decides the candidate bar's direction.
 * - The **input method** is an engine identity (Direct, Pinyin, Romaji→kana, Hangul 2-set). The engines have no
 *   settings, so there is nothing else to edit; changing it never rewrites a Button or an Effect (VAL-020/027 explain
 *   incompatible pairings instead).
 * Shared-use rules as for styles and feedback: editing a profile edits it everywhere; a keyboard's choice is a
 * reference; "Create independent copy" repoints one keyboard.
 */
object LanguageEditing {
    fun createLanguageProfile(ws: Workspace, name: String, languageTag: String): Pair<Workspace, String> {
        if (name.isBlank()) throw Refusal("A language profile needs a name")
        checkTag(languageTag)
        val id = freeId("lang-" + slug(name), ws.languageProfiles.map { it.id })
        return ws.copy(languageProfiles = ws.languageProfiles + LanguageProfile(id, languageTag.trim(), name = name.trim())) to id
    }

    fun renameLanguageProfile(ws: Workspace, id: String, name: String): Workspace {
        if (name.isBlank()) throw Refusal("A language profile needs a name")
        return update(ws, id) { it.copy(name = name.trim()) }
    }

    fun setLanguageTag(ws: Workspace, id: String, languageTag: String): Workspace {
        checkTag(languageTag); return update(ws, id) { it.copy(language = languageTag.trim()) }
    }

    /** The writing systems, in order: the first decides text direction. Only existing ones; none repeated. */
    fun setWritingSystems(ws: Workspace, id: String, writingSystemIds: List<String>): Workspace {
        writingSystemIds.forEach { w -> if (ws.writingSystems.none { it.id == w }) throw Refusal("There is no writing system '$w'") }
        if (writingSystemIds.toSet().size != writingSystemIds.size) throw Refusal("A writing system is listed twice")
        return update(ws, id) { it.copy(writingSystemIds = writingSystemIds) }
    }

    /** Which engine interprets input tokens. Changes this profile only: no Button, Effect, Group or Layout. */
    fun setInputMethod(ws: Workspace, id: String, method: InputMethodKind): Workspace = update(ws, id) { it.copy(inputMethod = method) }

    /** The rules of a RULES language (D53), replacing the old ones. Repeated "from"s are refused, not guessed between. */
    fun setRules(ws: Workspace, id: String, rules: List<TextRule>): Workspace {
        if (rules.any { it.from.isEmpty() }) throw Refusal("A rule needs letters to type")
        rules.groupBy { it.from }.entries.firstOrNull { it.value.size > 1 }?.let { throw Refusal("Typing \"${it.key}\" has more than one rule") }
        return update(ws, id) { it.copy(rules = rules) }
    }

    fun copyLanguageProfile(ws: Workspace, id: String): Pair<Workspace, String> {
        val p = profile(ws, id)
        val name = "${p.name ?: p.id} (copy)"
        val newId = freeId("lang-" + slug(name), ws.languageProfiles.map { it.id })
        return ws.copy(languageProfiles = ws.languageProfiles + p.copy(id = newId, name = name)) to newId
    }

    /** "Create independent copy" for one keyboard's starting language; switch Effects keep their own references. */
    fun detachLanguage(ws: Workspace, keyboardId: String): Pair<Workspace, String> {
        val k = ws.keyboards.firstOrNull { it.id == keyboardId } ?: throw Refusal("There is no keyboard '$keyboardId'")
        val current = k.languageProfileId ?: throw Refusal("This keyboard has no language profile yet; choose one first")
        val (copied, id) = copyLanguageProfile(ws, current)
        return copied.copy(keyboards = copied.keyboards.map { if (it.id == keyboardId) it.copy(languageProfileId = id) else it }) to id
    }

    fun usage(ws: Workspace, id: String, keyboardUsage: Map<ObjectRef, List<String>> = KeyboardEditing.usage(ws)) = LanguageUsage(
        keyboardsDirect = ws.keyboards.filter { it.languageProfileId == id }.map { it.id },
        switchEffects = ws.effects.filterIsInstance<Effect.SetInputMethod>().filter { it.languageProfileId == id }.map { it.id },
        keyboards = keyboardUsage[ObjectRef(Kind.LANGUAGE_PROFILE, id)].orEmpty(),
    )

    // --- Writing systems --------------------------------------------------------------------------------------------

    fun createWritingSystem(ws: Workspace, name: String, script: String, direction: TextDirection): Pair<Workspace, String> {
        if (name.isBlank()) throw Refusal("A writing system needs a name")
        checkScript(script)
        val id = freeId("script-" + slug(name), ws.writingSystems.map { it.id })
        return ws.copy(writingSystems = ws.writingSystems + WritingSystem(id, script.trim(), direction, name = name.trim())) to id
    }

    /** Text direction of a writing system: every profile listing it first follows. Never touches a Layout. */
    fun setWritingSystemDirection(ws: Workspace, id: String, direction: TextDirection): Workspace {
        if (ws.writingSystems.none { it.id == id }) throw Refusal("There is no writing system '$id'")
        return ws.copy(writingSystems = ws.writingSystems.map { if (it.id == id) it.copy(textDirection = direction) else it })
    }

    fun profilesUsingWritingSystem(ws: Workspace, id: String) = ws.languageProfiles.filter { id in it.writingSystemIds }.map { it.id }

    // --- helpers -------------------------------------------------------------------------------------------------------

    /** A plausible BCP 47 tag: letters, digits and hyphens, starting with a 2–3 letter language subtag. */
    private fun checkTag(tag: String) {
        // A private-use tag ("x-…", BCP 47) names a language of one's own, an invented one included (D53).
        if (!Regex("^([A-Za-z]{2,3}|[xX])(-[A-Za-z0-9]{1,8})*$").matches(tag.trim()) || tag.trim().equals("x", ignoreCase = true))
            throw Refusal("'$tag' isn't a language tag (for example en, zh-Hans, ar, or x-yours for a language of your own)")
    }

    /** An ISO 15924 script code: four letters, such as Latn, Arab or Hang. */
    private fun checkScript(script: String) {
        if (!Regex("^[A-Za-z]{4}$").matches(script.trim())) throw Refusal("'$script' isn't a script code (four letters, for example Latn or Arab)")
    }

    private fun profile(ws: Workspace, id: String) = ws.languageProfiles.firstOrNull { it.id == id } ?: throw Refusal("There is no language profile '$id'")

    private fun update(ws: Workspace, id: String, change: (LanguageProfile) -> LanguageProfile): Workspace {
        profile(ws, id); return ws.copy(languageProfiles = ws.languageProfiles.map { if (it.id == id) change(it) else it })
    }

    private fun slug(s: String) = s.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }.joinToString("")
        .replace(Regex("-+"), "-").trim('-').ifEmpty { "custom" }.take(48)

    private fun freeId(base: String, taken: List<String>) =
        generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
}
