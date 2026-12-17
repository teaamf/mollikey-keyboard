package dev.mollikey.core.model

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** JSON codec with bounded input (SEC-003). */
object Codec {
    const val MAX_JSON_BYTES = 2 * 1024 * 1024
    const val MAX_OBJECTS = 5000

    private val compact = Json { classDiscriminator = "type" }

    val json = Json(compact) {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    /** Canonical form used for hashing: no pretty print, defaults encoded, stable field order. */
    val canonical = Json {
        classDiscriminator = "type"
        encodeDefaults = true
        prettyPrint = false
    }

    sealed class Result {
        /** [notes]: what an upgrade from an older version changed (D42), for the author. */
        data class Ok(val workspace: Workspace, val notes: List<String> = emptyList()) : Result()
        data class Failure(val message: String) : Result()
    }

    fun decode(text: String): Result {
        if (text.toByteArray(Charsets.UTF_8).size > MAX_JSON_BYTES) {
            return Result.Failure("Configuration is larger than ${MAX_JSON_BYTES / 1024} KB")
        }
        val ws = try {
            val parsed = json.decodeFromString(Workspace.serializer(), text)
            if (objectCount(parsed) > MAX_OBJECTS) return Result.Failure("Configuration has more than $MAX_OBJECTS objects")
            withLegacySchemaIfOmitted(parsed) { json.parseToJsonElement(text) }
        } catch (_: SerializationException) {
            return Result.Failure("Invalid configuration: the JSON could not be read. Check brackets, quotes, and field types.")
        } catch (_: IllegalArgumentException) {
            return Result.Failure("Invalid configuration: a setting has an invalid value.")
        }
        return upgrade(ws)
    }

    internal fun upgrade(ws: Workspace): Result {
        if (ws.schemaVersion > Workspace.CURRENT_SCHEMA) {
            return Result.Failure("Configuration uses schema ${ws.schemaVersion}; this app supports up to ${Workspace.CURRENT_SCHEMA}")
        }
        val (migrated, notes) = Migrations.migrateWithNotes(ws)
        if (migrated.schemaVersion < Workspace.SPARSE_VARIANT_STYLE_SCHEMA) {
            return Result.Failure("Older state variants could not be converted safely. Resolve their overlaps before upgrading the configuration.")
        }
        return Result.Ok(migrated, notes)
    }

    fun encode(ws: Workspace): String = json.encodeToString(Workspace.serializer(), ws)

    /** Encode a saved edit or upgrade only if the draft can be reopened within the reader's limits. */
    internal fun encodeReadableDraft(ws: Workspace): String? {
        if (objectCount(ws) > MAX_OBJECTS) return null
        return encode(ws).takeIf { it.encodeToByteArray().size <= MAX_JSON_BYTES }
            ?: compact.encodeToString(Workspace.serializer(), ws).takeIf { it.encodeToByteArray().size <= MAX_JSON_BYTES }
    }

    /** Old standalone and nested workspaces omitted version 1; a new in-memory Workspace defaults to current. */
    internal fun withLegacySchemaIfOmitted(ws: Workspace, readEncoded: () -> JsonElement): Workspace {
        if (ws.schemaVersion != Workspace.CURRENT_SCHEMA) return ws
        // Inspect only a typed, bounded input. Malformed/deep values still fail the original typed decoder first.
        val encoded = readEncoded()
        return if (encoded is JsonObject && "schemaVersion" !in encoded) ws.copy(schemaVersion = 1) else ws
    }

    fun objectCount(ws: Workspace): Int = with(ws) {
        keyboards.size + groups.size + groupVariants.size + layouts.size + buttons.size + effects.size + states.size +
            assets.size + feedbackProfiles.size + styleProfiles.size + themes.size + payloads.size +
            deliveryPolicies.size + languageProfiles.size + writingSystems.size
    }
}

/** Forward migrations between schema versions. Version 1 is the first; add steps here, never edit old ones. */
object Migrations {
    fun migrateWithNotes(ws: Workspace): Pair<Workspace, List<String>> {
        val v1 = if (ws.schemaVersion < 1) ws.copy(schemaVersion = 1) else ws
        // Schema 3 already uses sparse per-property semantics. The old content heuristic must never rewrite it.
        if (v1.schemaVersion >= Workspace.SPARSE_VARIANT_STYLE_SCHEMA) return v1 to emptyList()
        // Preserve the original D42 migration, including old whole-style precedence, for legacy source only.
        val (migrated, notes) = VariantMigration.migrate(v1)
        // At the historical repair limit some overlaps may remain. Leave the original source available for repair.
        if (notes.isNotEmpty() && VariantMigration.hasConflicts(migrated)) return v1 to emptyList()
        // 1 -> 2: no change of structure (the toolbar is optional); the built-ins' toolbar is added by the configuration
        // service, which knows the built-ins (BuiltInUpgrades).
        val v2 = if (migrated.schemaVersion < 2) migrated.copy(schemaVersion = 2) else migrated
        // A note also tells the configuration service to persist a schema-only draft upgrade without an Undo step.
        return v2.copy(schemaVersion = Workspace.SPARSE_VARIANT_STYLE_SCHEMA) to
            (notes + "Configuration updated for per-property state styles")
    }
}
