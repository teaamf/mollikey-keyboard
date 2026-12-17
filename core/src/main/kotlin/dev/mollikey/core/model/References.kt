package dev.mollikey.core.model

import dev.mollikey.core.semantics.EffectSemantics
import dev.mollikey.core.semantics.RefKind
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The id namespaces of the configuration graph. GROUP covers Groups and GroupVariants (both are used as groups). */
enum class Kind {
    KEYBOARD, GROUP, LAYOUT, BUTTON, EFFECT, STATE, ASSET, FEEDBACK_PROFILE, STYLE_PROFILE, THEME, PAYLOAD,
    DELIVERY_POLICY, LANGUAGE_PROFILE, WRITING_SYSTEM,
}

/** A typed id: which object of the workspace it names. */
data class ObjectRef(val kind: Kind, val id: String)

/**
 * The single description of every id and every reference in the model (D34). One traversal rewrites each object's own
 * id with [ids] and each reference with [refs]; recording the references and remapping ids for import both use it,
 * so they cannot disagree. Effect references come from the Effect semantics registry (D29).
 *
 * A new reference field must be added here; `PackageTest` renames every id of every built-in keyboard and checks
 * that nothing dangles and behaviour is unchanged, which fails if a field is missed.
 */
object References {
    fun interface Mapper { fun map(kind: Kind, id: String): String }

    val identity = Mapper { _, id -> id }

    /** Every object of [ws] with its kind, in workspace order. */
    fun objects(ws: Workspace): List<Pair<ObjectRef, Any>> =
        ws.keyboards.map { ObjectRef(Kind.KEYBOARD, it.id) to it } +
        ws.groups.map { ObjectRef(Kind.GROUP, it.id) to it } +
        ws.groupVariants.map { ObjectRef(Kind.GROUP, it.id) to it } +
        ws.layouts.map { ObjectRef(Kind.LAYOUT, it.id) to it } +
        ws.buttons.map { ObjectRef(Kind.BUTTON, it.id) to it } +
        ws.effects.map { ObjectRef(Kind.EFFECT, it.id) to it } +
        ws.states.map { ObjectRef(Kind.STATE, it.id) to it } +
        ws.assets.map { ObjectRef(Kind.ASSET, it.id) to it } +
        ws.feedbackProfiles.map { ObjectRef(Kind.FEEDBACK_PROFILE, it.id) to it } +
        ws.styleProfiles.map { ObjectRef(Kind.STYLE_PROFILE, it.id) to it } +
        ws.themes.map { ObjectRef(Kind.THEME, it.id) to it } +
        ws.payloads.map { ObjectRef(Kind.PAYLOAD, it.id) to it } +
        ws.deliveryPolicies.map { ObjectRef(Kind.DELIVERY_POLICY, it.id) to it } +
        ws.languageProfiles.map { ObjectRef(Kind.LANGUAGE_PROFILE, it.id) to it } +
        ws.writingSystems.map { ObjectRef(Kind.WRITING_SYSTEM, it.id) to it }

    /** The references one object makes, in declaration order. */
    fun referencesOf(obj: Any): List<ObjectRef> {
        // Effects: straight from the registry, without the serialized round trip that rewriting needs (this runs for
        // every object of every keyboard when usage is computed).
        if (obj is Effect) return EffectSemantics.references(obj).map { ObjectRef(kindOf(it.kind), it.id) }
        val out = mutableListOf<ObjectRef>()
        rewriteObject(obj, identity) { kind, id -> out += ObjectRef(kind, id); id }
        return out
    }

    /** [ws] with object ids rewritten by [ids] and references by [refs]. */
    fun rewrite(ws: Workspace, ids: Mapper, refs: Mapper = ids): Workspace = ws.copy(
        app = rewriteObject(ws.app, ids, refs) as AppSettings,
        keyboards = ws.keyboards.map { rewriteObject(it, ids, refs) as Keyboard },
        groups = ws.groups.map { rewriteObject(it, ids, refs) as Group },
        groupVariants = ws.groupVariants.map { rewriteObject(it, ids, refs) as GroupVariant },
        layouts = ws.layouts.map { rewriteObject(it, ids, refs) as Layout },
        buttons = ws.buttons.map { rewriteObject(it, ids, refs) as Button },
        effects = ws.effects.map { rewriteObject(it, ids, refs) as Effect },
        states = ws.states.map { rewriteObject(it, ids, refs) as StateDef },
        assets = ws.assets.map { rewriteObject(it, ids, refs) as Asset },
        feedbackProfiles = ws.feedbackProfiles.map { rewriteObject(it, ids, refs) as FeedbackProfile },
        styleProfiles = ws.styleProfiles.map { rewriteObject(it, ids, refs) as StyleProfile },
        themes = ws.themes.map { rewriteObject(it, ids, refs) as Theme },
        payloads = ws.payloads.map { rewriteObject(it, ids, refs) as CommunicationPayload },
        deliveryPolicies = ws.deliveryPolicies.map { rewriteObject(it, ids, refs) as DeliveryPolicy },
        languageProfiles = ws.languageProfiles.map { rewriteObject(it, ids, refs) as LanguageProfile },
        writingSystems = ws.writingSystems.map { rewriteObject(it, ids, refs) as WritingSystem },
    )

    /** One object with its own id rewritten by [ids] and its references by [refs]. */
    fun rewriteObject(obj: Any, ids: Mapper, refs: Mapper): Any {
        fun r(kind: Kind, id: String) = refs.map(kind, id)
        fun rn(kind: Kind, id: String?) = id?.let { r(kind, it) }
        fun feedback(f: FeedbackProfile) = f.copy(soundAssetId = rn(Kind.ASSET, f.soundAssetId))
        fun bindings(b: List<Binding>) = b.map { it.copy(effectId = r(Kind.EFFECT, it.effectId)) }
        fun presentation(p: Presentation) = p.copy(iconAssetId = rn(Kind.ASSET, p.iconAssetId), imageAssetId = rn(Kind.ASSET, p.imageAssetId))
        return when (obj) {
            is AppSettings -> obj.copy(feedback = obj.feedback?.let(::feedback))
            is Keyboard -> obj.copy(
                id = ids.map(Kind.KEYBOARD, obj.id),
                groupIds = obj.groupIds.map { r(Kind.GROUP, it) },
                stateIds = obj.stateIds.map { r(Kind.STATE, it) },
                languageProfileId = rn(Kind.LANGUAGE_PROFILE, obj.languageProfileId),
                feedbackProfileId = rn(Kind.FEEDBACK_PROFILE, obj.feedbackProfileId),
                themeId = rn(Kind.THEME, obj.themeId),
                toolbarGroupId = rn(Kind.GROUP, obj.toolbarGroupId),
            )
            is Group -> obj.copy(
                id = ids.map(Kind.GROUP, obj.id),
                layoutId = r(Kind.LAYOUT, obj.layoutId),
                placements = obj.placements.map { it.copy(buttonId = r(Kind.BUTTON, it.buttonId)) },
                feedbackProfileId = rn(Kind.FEEDBACK_PROFILE, obj.feedbackProfileId),
                feedbackOverride = obj.feedbackOverride?.let(::feedback),
                styleProfileId = rn(Kind.STYLE_PROFILE, obj.styleProfileId),
            )
            is GroupVariant -> obj.copy(
                id = ids.map(Kind.GROUP, obj.id),
                baseGroupId = r(Kind.GROUP, obj.baseGroupId),
                overrides = obj.overrides.map { o ->
                    o.copy(buttonId = r(Kind.BUTTON, o.buttonId), replaceWithButtonId = rn(Kind.BUTTON, o.replaceWithButtonId),
                        effectId = rn(Kind.EFFECT, o.effectId))
                },
            )
            is Layout -> obj.copy(id = ids.map(Kind.LAYOUT, obj.id))
            is Button -> obj.copy(
                id = ids.map(Kind.BUTTON, obj.id),
                presentation = presentation(obj.presentation),
                bindings = bindings(obj.bindings),
                stateVariants = obj.stateVariants.map { v ->
                    v.copy(condition = v.condition.copy(stateId = r(Kind.STATE, v.condition.stateId)),
                        andWhen = v.andWhen.map { it.copy(stateId = r(Kind.STATE, it.stateId)) },
                        presentation = v.presentation?.let(::presentation), bindings = v.bindings?.let(::bindings))
                },
                feedbackProfileId = rn(Kind.FEEDBACK_PROFILE, obj.feedbackProfileId),
                feedbackOverride = obj.feedbackOverride?.let(::feedback),
                styleProfileId = rn(Kind.STYLE_PROFILE, obj.styleProfileId),
            )
            is Effect -> rewriteEffect(obj, ids, refs)
            is StateDef -> obj.copy(id = ids.map(Kind.STATE, obj.id))
            is Asset -> obj.copy(id = ids.map(Kind.ASSET, obj.id))
            is FeedbackProfile -> feedback(obj).copy(id = ids.map(Kind.FEEDBACK_PROFILE, obj.id))
            is StyleProfile -> obj.copy(id = ids.map(Kind.STYLE_PROFILE, obj.id))
            is Theme -> obj.copy(
                id = ids.map(Kind.THEME, obj.id),
                keyboardStyleId = rn(Kind.STYLE_PROFILE, obj.keyboardStyleId), groupStyleId = rn(Kind.STYLE_PROFILE, obj.groupStyleId),
                buttonStyleId = rn(Kind.STYLE_PROFILE, obj.buttonStyleId), popupStyleId = rn(Kind.STYLE_PROFILE, obj.popupStyleId),
                candidateStyleId = rn(Kind.STYLE_PROFILE, obj.candidateStyleId),
            )
            is CommunicationPayload -> obj.copy(
                id = ids.map(Kind.PAYLOAD, obj.id),
                imageAssetId = rn(Kind.ASSET, obj.imageAssetId), audioAssetId = rn(Kind.ASSET, obj.audioAssetId),
                deliveryPolicyId = rn(Kind.DELIVERY_POLICY, obj.deliveryPolicyId),
            )
            is DeliveryPolicy -> obj.copy(id = ids.map(Kind.DELIVERY_POLICY, obj.id))
            is LanguageProfile -> obj.copy(
                id = ids.map(Kind.LANGUAGE_PROFILE, obj.id),
                writingSystemIds = obj.writingSystemIds.map { r(Kind.WRITING_SYSTEM, it) },
            )
            is WritingSystem -> obj.copy(id = ids.map(Kind.WRITING_SYSTEM, obj.id))
            else -> error("Not a configuration object: ${obj::class.simpleName}")
        }
    }

    /** Effects are rewritten through their serialized form, using the reference fields the registry declares. */
    private fun rewriteEffect(e: Effect, ids: Mapper, refs: Mapper): Effect {
        var json: JsonObject = Codec.canonical.encodeToJsonElement(Effect.serializer(), e).jsonObject
        json = JsonObject(json + ("id" to JsonPrimitive(ids.map(Kind.EFFECT, e.id))))
        for (ref in EffectSemantics.references(e)) {
            val current = json[ref.field]?.jsonPrimitive?.content ?: error("Effect ${e.id} has no field ${ref.field}")
            json = JsonObject(json + (ref.field to JsonPrimitive(refs.map(kindOf(ref.kind), current))))
        }
        return Codec.canonical.decodeFromJsonElement(Effect.serializer(), json)
    }

    private fun kindOf(k: RefKind) = when (k) {
        RefKind.STATE -> Kind.STATE
        RefKind.GROUP -> Kind.GROUP
        RefKind.KEYBOARD -> Kind.KEYBOARD
        RefKind.LANGUAGE_PROFILE -> Kind.LANGUAGE_PROFILE
        RefKind.ASSET -> Kind.ASSET
        RefKind.PAYLOAD -> Kind.PAYLOAD
    }
}
