package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.assets.KeyboardArchive
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.CompiledBundle
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.compile.KeyFace
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.ActiveConfiguration
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.edit.KeyboardPackage
import dev.mollikey.core.edit.KeyboardPackages
import dev.mollikey.core.edit.PackArchive
import dev.mollikey.core.model.Codec
import dev.mollikey.core.model.Effect
import dev.mollikey.core.model.StateCondition
import dev.mollikey.core.model.StateLifetime
import dev.mollikey.core.model.StateVariant
import dev.mollikey.core.model.StyleProperties
import dev.mollikey.core.model.Workspace
import dev.mollikey.core.resolve.Style
import dev.mollikey.core.templates.Templates
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class VariantStyleCompatibilityTest {
    @get:Rule val tmp = TemporaryFolder()
    private val boardId = "legacy-style-board"
    private val groupId = "legacy-style-group"
    private val buttonId = "legacy-style-key"
    private val both = mapOf("mode" to "on", "tone" to "loud")

    // Captured from shipping Codec, Compiler and GenerationStore at 190870b, before the style-format changes.
    // ZIP preserves source/derivative hashes across Git checkout newline settings. No owner/device data is present.
    private fun fixture(kind: String): Map<String, ByteArray> = buildMap {
        ZipInputStream(requireNotNull(javaClass.getResourceAsStream("/variant-style-format16.zip"))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name.startsWith("$kind/")) put(entry.name.removePrefix("$kind/"), zip.readBytes())
            }
        }
    }

    private fun disjoint(): Workspace {
        val raw = fixture("schema-2").getValue("workspace.json").decodeToString()
        val seed = (Codec.decode(raw) as Codec.Result.Ok).workspace
        return seed.copy(schemaVersion = Workspace.CURRENT_SCHEMA, buttons = seed.buttons.map { b ->
            if (b.id != buttonId) b else b.copy(stateVariants = listOf(
                b.stateVariants[0].copy(styleOverride = StyleProperties(background = "#202020", fontSizeSp = 21f, cornerRadiusDp = 9f, paddingDp = 6f)),
                b.stateVariants[1].copy(styleOverride = StyleProperties(foreground = "#FFFFFFFF", fontWeight = 600, borderWidthDp = 3f, borderColor = "#FF9966")),
            ))
        })
    }

    private fun compile(w: Workspace): CompiledBundle = when (val r = Compiler.compile(w)) {
        is CompileResult.Ok -> r.bundle
        is CompileResult.Rejected -> throw AssertionError("D35 disjoint properties should compile: ${r.report.errors}")
    }
    private fun CompiledBundle.face(at: Map<String, String>) = keyboard(boardId).groups.getValue(groupId).keys.single().face(at)

    private fun installGeneration(dir: File, raw: Map<String, ByteArray>) {
        for (name in listOf("ACTIVE", "generations/1.json", "generations/1.sha256", "generations/1.source.json", "generations/1.source.sha256")) {
            File(dir, name).also { it.parentFile.mkdirs() }.writeBytes(raw.getValue(name))
        }
    }

    private fun assertLegacyFaces(kind: String, bundle: CompiledBundle, raw: Map<String, ByteArray>) {
        val states = mutableSetOf<Map<String, String>>()
        for (line in raw.getValue("faces.jsonl").decodeToString().lineSequence().filter { it.isNotBlank() }) {
            val record = Codec.json.parseToJsonElement(line).jsonObject
            val at = listOf("mode", "tone").associateWith { record.getValue(it).jsonPrimitive.content }
            assertTrue("Duplicate captured assignment", states.add(at))
            val expected = Codec.json.decodeFromJsonElement(KeyFace.serializer(), record.getValue("face"))
            assertEquals("$kind at $at keeps old whole-style behavior", expected, bundle.face(at))
        }
        assertEquals(4, states.size)
    }

    private fun replacingConfiguration(archive: ByteArray, configuration: String): ByteArray {
        val out = ByteArrayOutputStream()
        var replaced = false
        ZipInputStream(ByteArrayInputStream(archive)).use { input ->
            ZipOutputStream(out).use { zip ->
                while (true) {
                    val e = input.nextEntry ?: break
                    zip.putNextEntry(ZipEntry(e.name))
                    if (e.name == "configuration.json") {
                        assertFalse("Duplicate fixture configuration", replaced)
                        zip.write(configuration.encodeToByteArray()); replaced = true
                    } else input.copyTo(zip)
                    zip.closeEntry()
                }
            }
        }
        assertTrue("The shipping writer must put configuration in the archive", replaced)
        return out.toByteArray()
    }

    @Test fun disjointStylePropertiesComposeInEveryInteractionAndDoNotDependOnVariantOrder() {
        val w = disjoint()
        val normal = Style("#202020", "#FFFFFFFF", 21f, 600, 9f, 3f, "#FF9966", 6f)
        val b = compile(w)
        val face = b.face(both)
        assertEquals(normal, face.style)
        assertEquals(normal.copy(background = "#304030", fontWeight = 700), face.pressedStyle)
        assertEquals(normal.copy(foreground = "#F0F0F0", borderWidthDp = 2f, borderColor = "#FF7FB0FF"), face.selectedStyle)
        assertEquals(normal.copy(fontSizeSp = 17f, paddingDp = 5f), face.disabledStyle)
        val reversed = compile(w.copy(buttons = w.buttons.map { it.copy(stateVariants = it.stateVariants.reversed()) }))
        for (mode in listOf("on", "off")) for (tone in listOf("loud", "quiet")) {
            val at = mapOf("mode" to mode, "tone" to tone)
            assertEquals("All faces remain order independent at $at", b.face(at), reversed.face(at))
        }
        val explanation = requireNotNull(Compiler.explain(w, boardId, groupId, buttonId, both))
        assertEquals("An explicit override equal to the default still has authored provenance", "button '$buttonId' state variant", explanation["style.foreground"])
        assertEquals("button '$buttonId' state variant", explanation["style.borderColor"])
        assertEquals("default", Compiler.explain(w, boardId, groupId, buttonId, both + ("tone" to "quiet"))?.get("style.foreground"))
        val agreeing = w.copy(buttons = w.buttons.map { key -> key.copy(stateVariants = key.stateVariants.mapIndexed { i, variant ->
            if (i == 0) variant.copy(styleOverride = variant.styleOverride!!.copy(fontWeight = 600)) else variant
        }) })
        assertEquals("Agreeing assignments may overlap other disjoint assignments", face, compile(agreeing).face(both))
    }

    @Test fun currentSchemaRoundTripDoesNotMigrateAwayDisjointStyleRows() {
        val w = disjoint()
        val decoded = Codec.decode(Codec.encode(w)) as Codec.Result.Ok
        assertEquals("The legacy ordered-style upgrader must never delete current authored fields", w.buttons, decoded.workspace.buttons)
        assertTrue("A current schema is already migrated: ${decoded.notes}", decoded.notes.isEmpty())
    }

    @Test fun currentActivationKeepsTheAuthoredMaskAndMixedFacesOnRestart() {
        val w = disjoint()
        fun service() = LocalConfigurationService(GenerationStore(tmp.root)) { w }
        assertTrue(service().activate() is ActivateResult.Activated)
        val restarted = service().active()
        assertEquals(ActiveConfiguration.Source.ACTIVE, restarted.source)
        assertEquals(1, restarted.generation)
        val key = restarted.bundle.keyboard(boardId).groups.getValue(groupId).keys.single()
        val authored = w.buttons.single { it.id == buttonId }.stateVariants.map { it.styleOverride }
        assertEquals("The stored mask includes the authored foreground equal to the inherited value", authored, key.variants.map { it.authoredStyle })
        val mixed = key.face(both)
        assertEquals(Style("#202020", "#FFFFFFFF", 21f, 600, 9f, 3f, "#FF9966", 6f), mixed.style)
        assertEquals(2f, mixed.selectedStyle.borderWidthDp)
        assertEquals("#304030", mixed.pressedStyle.background)
        assertEquals(17f, mixed.disabledStyle.fontSizeSp)
    }

    @Test fun genuineLegacyGenerationsPreserveRuntimeFacesWhenLoadedAndKeepVerifiedSourceBytes() {
        for (kind in listOf("legacy-1", "schema-2")) {
            val dir = tmp.newFolder(kind)
            val raw = fixture(kind)
            installGeneration(dir, raw)
            assertEquals(16, Compiler.decode(raw.getValue("generations/1.json").decodeToString()).format)
            val s = LocalConfigurationService(GenerationStore(dir)) { Templates.workspace() }
            val active = s.active()
            assertEquals(ActiveConfiguration.Source.ACTIVE, active.source)
            assertEquals(1, active.generation)
            assertEquals(CompiledBundle.FORMAT, active.bundle.format)
            assertLegacyFaces(kind, active.bundle, raw)
            for (name in listOf("ACTIVE", "generations/1.source.json", "generations/1.source.sha256")) {
                assertArrayEquals("$kind retains $name", raw.getValue(name), File(dir, name).readBytes())
            }
            val rebuilt = File(dir, "generations/1.json").readText()
            assertEquals(CompiledBundle.FORMAT, Compiler.decode(rebuilt).format)
            assertEquals(Compiler.sha256(rebuilt), File(dir, "generations/1.sha256").readText().trim())
        }
    }

    @Test fun conflictingPropertiesStillRejectAndRawLegacyModelsCannotWriteNewSemantics() {
        val w = disjoint()
        assertTrue("A raw schema-2 compile must not allow data its decoder would discard", Compiler.compile(w.copy(schemaVersion = 2)) is CompileResult.Rejected)
        val pairs = listOf(
            Triple("background", StyleProperties(background = "#202020"), StyleProperties(background = "#303030")),
            Triple("foreground", StyleProperties(foreground = "#FFFFFF"), StyleProperties(foreground = "#EEEEEE")),
            Triple("font size", StyleProperties(fontSizeSp = 20f), StyleProperties(fontSizeSp = 21f)),
            Triple("font weight", StyleProperties(fontWeight = 400), StyleProperties(fontWeight = 500)),
            Triple("corner radius", StyleProperties(cornerRadiusDp = 4f), StyleProperties(cornerRadiusDp = 6f)),
            Triple("border width", StyleProperties(borderWidthDp = 1f), StyleProperties(borderWidthDp = 2f)),
            Triple("border colour", StyleProperties(borderColor = "#FFFFFF"), StyleProperties(borderColor = "#FF9966")),
            Triple("padding", StyleProperties(paddingDp = 3f), StyleProperties(paddingDp = 4f)),
        )
        for ((field, a, b) in pairs) {
            val conflicting = w.copy(buttons = w.buttons.map { key -> key.copy(stateVariants = listOf(
                key.stateVariants[0].copy(styleOverride = a), key.stateVariants[1].copy(styleOverride = b),
            )) })
            val r = Compiler.compile(conflicting)
            assertTrue("The overlapping variants must refuse $field", r is CompileResult.Rejected && r.report.errors.any { it.rule == "VAL-025" && field in it.message })
            val decoded = Codec.decode(Codec.encode(conflicting)) as Codec.Result.Ok
            assertEquals("Current-schema invalid work remains visible to the validator, not silently rewritten", conflicting.buttons, decoded.workspace.buttons)
        }
    }

    @Test fun standalonePackageArchiveAndPackDecodeUseTheSameLegacyBoundary() {
        val raw1 = fixture("legacy-1")
        val raw2 = fixture("schema-2")
        val old1 = Codec.json.parseToJsonElement(raw1.getValue("workspace.json").decodeToString()).jsonObject
        val old2 = Codec.json.parseToJsonElement(raw2.getValue("workspace.json").decodeToString()).jsonObject
        val modern = disjoint()
        val newInput = Codec.json.parseToJsonElement(Codec.encode(modern)).jsonObject
        for ((input, legacy) in listOf(old1 to "legacy-1", JsonObject(old1 - "schemaVersion") to "legacy-1", old2 to "schema-2", newInput to null)) {
            val pkg = KeyboardPackage(KeyboardPackage.FORMAT, KeyboardPackage.VERSION, boardId, modern)
            val wrapper = JsonObject(Codec.json.parseToJsonElement(KeyboardPackages.encode(pkg)).jsonObject + ("workspace" to input))
            val archive = (KeyboardArchive.write(pkg) { null } as KeyboardArchive.Written.Ok).bytes
            val pack = PackArchive.write("test.style", "Synthetic styles", 1, "CC0", null, modern)
            val reads = mapOf(
                "workspace" to (Codec.decode(input.toString()) as Codec.Result.Ok).workspace,
                "package" to requireNotNull(KeyboardPackages.decode(wrapper.toString()).first).workspace,
                "archive" to (KeyboardArchive.read(replacingConfiguration(archive, wrapper.toString())) as KeyboardArchive.Read.Ok).pkg.workspace,
                "pack" to (PackArchive.read(replacingConfiguration(pack, input.toString())) as PackArchive.Read.Ok).pack.workspace,
            )
            for ((route, w) in reads) {
                assertEquals("$route must return current workspace schema", Workspace.CURRENT_SCHEMA, w.schemaVersion)
                if (legacy == null) assertEquals("$route must preserve both authored fragments", modern.buttons, w.buttons)
                else assertLegacyFaces("$route/$legacy", compile(w), if (legacy == "legacy-1") raw1 else raw2)
            }
        }
    }

    @Test fun schemaOnlyDraftUpgradeRetriesAfterWriteFailureAndKeepsUndoRedo() {
        val old = fixture("schema-2").getValue("workspace.json").decodeToString()
        val current = (Codec.decode(old) as Codec.Result.Ok).workspace
        val changed = disjoint()
        val s = LocalConfigurationService(GenerationStore(tmp.root)) { current }
        s.saveDraftJson(old)
        s.saveDraftJson(Codec.encode(changed))
        assertTrue(s.undo() is EditResult.Applied)
        assertEquals(old, s.draftJson())
        val labels = s.undoLabel() to s.redoLabel()
        assertTrue(s.canRedo())

        val blockedTemp = File(tmp.root, ".workspace.json.tmp")
        assertTrue(blockedTemp.mkdir())
        assertEquals("Failed persistence leaves the draft usable in memory", current, s.draft().workspace)
        assertEquals("Failed persistence leaves the original bytes usable", old, s.draftJson())
        assertEquals(labels, s.undoLabel() to s.redoLabel())
        assertTrue(blockedTemp.delete())

        assertEquals(current, s.draft().workspace)
        val persisted = s.draftJson()
        assertNotEquals(old, persisted)
        assertEquals(Workspace.CURRENT_SCHEMA.toString(), Codec.json.parseToJsonElement(persisted).jsonObject.getValue("schemaVersion").jsonPrimitive.content)
        assertTrue("Reading the upgraded draft does not upgrade again", s.draft().notes.isEmpty())
        assertEquals(labels, s.undoLabel() to s.redoLabel())
        assertTrue(s.redo() is EditResult.Applied)
        assertEquals(changed.buttons, s.draft().workspace!!.buttons)
        val restarted = LocalConfigurationService(GenerationStore(tmp.root)) { current }
        assertEquals(changed.buttons, restarted.draft().workspace!!.buttons)
        assertEquals(3f, restarted.draft().bundle!!.face(both).style.borderWidthDp)
    }

    @Test fun legacyRebuildWithBlockedDerivativeWriteUsesVerifiedSourceAndRecoversOnRestart() {
        val raw = fixture("schema-2")
        for (blocked in listOf("json", "sha256")) {
            val dir = tmp.newFolder("blocked-$blocked")
            installGeneration(dir, raw)
            val blocker = File(dir, "generations/.1.$blocked.tmp")
            assertTrue(blocker.mkdir())
            fun service() = LocalConfigurationService(GenerationStore(dir)) { Templates.workspace() }
            val active = service().active()
            assertEquals(ActiveConfiguration.Source.ACTIVE, active.source)
            assertEquals(CompiledBundle.FORMAT, active.bundle.format)
            assertLegacyFaces("blocked $blocked", active.bundle, raw)
            for (name in listOf("ACTIVE", "generations/1.sha256", "generations/1.source.json", "generations/1.source.sha256")) {
                assertArrayEquals("The failed write preserves $name", raw.getValue(name), File(dir, name).readBytes())
            }
            val derivative = File(dir, "generations/1.json")
            if (blocked == "json") assertArrayEquals(raw.getValue("generations/1.json"), derivative.readBytes())
            else {
                assertEquals(CompiledBundle.FORMAT, Compiler.decode(derivative.readText()).format)
                assertNotEquals("A late failure leaves the derivative hash stale", Compiler.sha256(derivative.readText()),
                    File(dir, "generations/1.sha256").readText().trim())
            }
            assertTrue(blocker.delete())
            assertLegacyFaces("restarted after $blocked", service().active().bundle, raw)
            val newDerivative = derivative.readText()
            assertEquals(CompiledBundle.FORMAT, Compiler.decode(newDerivative).format)
            assertEquals(Compiler.sha256(newDerivative), File(dir, "generations/1.sha256").readText().trim())
            assertArrayEquals(raw.getValue("generations/1.source.json"), File(dir, "generations/1.source.json").readBytes())
        }
    }

    @Test fun activatingBeforeReadingLegacyGenerationKeepsTheRecoverablePredecessor() {
        val raw = fixture("schema-2")
        installGeneration(tmp.root, raw)
        val generations = File(tmp.root, "generations")
        val staged = Codec.encode(Fixtures.minimal())
        fun stage(n: Int, source: String) {
            File(generations, "$n.source.json").writeText(source)
            File(generations, "$n.source.sha256").writeText(Compiler.sha256(source))
        }
        stage(2, staged)
        val blocker = File(generations, ".1.json.tmp")
        assertTrue(blocker.mkdir())
        fun service() = LocalConfigurationService(GenerationStore(tmp.root)) { Templates.workspace() }

        val s = service()
        val result = s.activate() as ActivateResult.Activated
        assertEquals(3, result.generation)
        assertArrayEquals("Pruning must retain the verified old source", raw.getValue("generations/1.source.json"),
            File(generations, "1.source.json").takeIf(File::isFile)?.readBytes())
        assertArrayEquals("The blocked cache write leaves the old derivative intact", raw.getValue("generations/1.json"),
            File(generations, "1.json").readBytes())
        assertFalse("An unpublished source must not replace the older recovery slot", File(generations, "2.source.json").exists())

        File(generations, "3.json").appendText("corrupt")
        File(generations, "3.source.json").appendText("corrupt")
        stage(4, staged)
        val recovered = service().active()
        assertEquals(ActiveConfiguration.Source.FALLBACK, recovered.source)
        assertEquals(1, recovered.generation)
        assertLegacyFaces("recovery after activation", recovered.bundle, raw)
        assertFalse("The unpublished source must not be loaded even after the published generation is damaged", File(generations, "4.json").exists())
    }

    @Test fun automaticUpgradeNeverReplacesAReadableDraftWithOversizedJson() {
        val seed = Fixtures.minimal()
        val compact = Json { classDiscriminator = "type" }
        for (includeSchema in listOf(true, false)) {
            fun old(payload: String): String {
                val ws = seed.copy(schemaVersion = 2, effects = seed.effects + Effect.CommitText("large-unbound", payload))
                val json = compact.encodeToString(Workspace.serializer(), ws)
                return if (includeSchema) json else json.removePrefix("{\"schemaVersion\":2,").let { "{$it" }
            }
            val payload = "a".repeat(Codec.MAX_JSON_BYTES - old("").encodeToByteArray().size)
            val before = old(payload)
            assertEquals(Codec.MAX_JSON_BYTES, before.encodeToByteArray().size)
            val dir = tmp.newFolder("bounded-$includeSchema")
            val store = GenerationStore(dir)
            store.saveDraft(before)
            fun service() = LocalConfigurationService(GenerationStore(dir)) { seed }

            val upgraded = service().draft()
            assertNotNull("The original draft is readable", upgraded.bundle)
            assertEquals(payload, (upgraded.workspace!!.effects.last() as Effect.CommitText).text)
            assertTrue("The pretty encoding exceeds the read limit", Codec.encode(upgraded.workspace).encodeToByteArray().size > Codec.MAX_JSON_BYTES)
            val onDisk = store.loadDraft()!!
            if (includeSchema) {
                assertNotEquals("The compact upgrade fits and is saved", before, onDisk)
                assertTrue("Current version is recorded", service().draft().notes.isEmpty())
            } else {
                assertTrue("Even compact schema 3 cannot fit", compact.encodeToString(Workspace.serializer(), upgraded.workspace)
                    .encodeToByteArray().size > Codec.MAX_JSON_BYTES)
                assertTrue("The original bytes must remain if the upgrade cannot fit", before == onDisk)
            }
            val restarted = service().draft()
            assertNotNull("The draft remains usable after restart", restarted.bundle)
            assertEquals(payload, (restarted.workspace!!.effects.last() as Effect.CommitText).text)
        }
    }

    @Test fun conversionLimitDoesNotGiveUnresolvedLegacyRowsNewStyleSemantics() {
        fun legacy(pairs: Int): Workspace {
            val w = Fixtures.minimal()
            val values = listOf("upper") + (1 until pairs).map { "value-$it" }
            return w.copy(
                schemaVersion = 1,
                states = w.states.map { it.copy(values = values, initial = values.first(), lifetime = StateLifetime.STICKY, resetValue = null) },
                buttons = w.buttons.map { b -> if (b.id != "a") b else b.copy(stateVariants = values.flatMap { value ->
                    val condition = StateCondition("case", value)
                    listOf(StateVariant(condition, styleOverride = StyleProperties(background = "#FF223344")),
                        StateVariant(condition, styleOverride = StyleProperties(borderWidthDp = 3f)))
                }) },
            )
        }
        val atLimit = Codec.decode(Codec.encode(legacy(64))) as Codec.Result.Ok
        assertEquals(Workspace.CURRENT_SCHEMA, atLimit.workspace.schemaVersion)
        val repaired = Compiler.compile(atLimit.workspace)
        assertTrue(repaired.toString().take(1400), repaired is CompileResult.Ok)

        val tooMany = legacy(65)
        val json = Codec.encode(tooMany)
        val store = GenerationStore(tmp.root)
        store.saveDraft(json)
        val s = LocalConfigurationService(store) { Fixtures.minimal() }
        assertNull("An unresolved ordered legacy row cannot be accepted as a modern sparse assignment", s.draft().bundle)
        assertEquals(json, s.draftJson())
        assertTrue(s.activate() is ActivateResult.Unreadable)
        val pkg = KeyboardPackage(KeyboardPackage.FORMAT, KeyboardPackage.VERSION, "kb", tooMany)
        assertNull(KeyboardPackages.decode(KeyboardPackages.encode(pkg)).first)
        assertTrue(PackArchive.read(PackArchive.write("test.style", "Synthetic styles", 1, "CC0", null, tooMany)) is PackArchive.Read.Refused)
    }
}
