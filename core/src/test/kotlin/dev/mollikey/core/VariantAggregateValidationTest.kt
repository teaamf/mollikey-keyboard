package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.assets.KeyboardArchive
import dev.mollikey.core.assets.PackPayloadStore
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.CompiledBundle
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.compile.KeyFace
import dev.mollikey.core.config.*
import dev.mollikey.core.edit.KeyboardPackages
import dev.mollikey.core.edit.PackArchive
import dev.mollikey.core.model.*
import dev.mollikey.core.templates.Templates
import dev.mollikey.core.validation.Validator
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream
import javax.imageio.ImageIO

class VariantAggregateValidationTest {
    @get:Rule val tmp = TemporaryFolder()

    // Captured from shipping source 48ad905. The ZIP preserves the source, derivative and their hashes byte for byte.
    private val captured by lazy {
        buildMap {
            ZipInputStream(checkNotNull(javaClass.getResourceAsStream("/variant-aggregate-format17.zip"))).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    put(entry.name, zip.readBytes())
                }
            }
        }
    }
    private val original by lazy { (Codec.decode(captured.getValue("workspace.json").decodeToString()) as Codec.Result.Ok).workspace }

    private fun validWorkspace(): Workspace = original.copy(
        buttons = original.buttons.map { b -> when (b.id) {
            "symbols" -> b.copy(stateVariants = b.stateVariants.mapIndexed { index, variant -> variant.copy(
                presentation = Presentation(symbol = "copy"),
                styleOverride = if (index == 0) StyleProperties(background = "#345678") else StyleProperties(borderWidthDp = 3f),
            ) })
            "pictures", "timing" -> b.copy(stateVariants = listOf(b.stateVariants.first(),
                b.stateVariants.last().copy(condition = StateCondition("mode", "off"))))
            else -> b
        } },
        groupVariants = original.groupVariants.map { v -> v.copy(overrides = v.overrides.filter { it.replaceWithButtonId != null }) },
    )

    private fun service(store: GenerationStore) = LocalConfigurationService(store) { Templates.workspace() }

    private fun installCaptured(dir: File): GenerationStore {
        for ((path, bytes) in captured) if (path == "ACTIVE" || path.startsWith("generations/")) {
            val file = File(dir, path)
            file.parentFile.mkdirs()
            file.writeBytes(bytes)
        }
        return GenerationStore(dir)
    }

    @Test fun matchingSymbolRowsRejectRegardlessOfOrder() {
        for (ws in listOf(original, original.copy(buttons = original.buttons.map { it.copy(stateVariants = it.stateVariants.reversed()) }))) {
            val errors = Validator.validate(ws).errors
            assertTrue("The overlapping symbol assignments must be rejected by VAL-025: $errors", errors.any {
                it.rule == "VAL-025" && "symbols" in it.where && "symbol" in it.message && "mode=on" in it.message && "tone=loud" in it.message
            })
        }
    }

    @Test fun matchingPictureRowsRejectTheCombinedImageAndIcon() {
        val errors = Validator.validate(original).errors
        assertTrue("A resolved face with both pictures must be rejected by VAL-024: $errors", errors.any {
            it.rule == "VAL-024" && "pictures" in it.where && "mode=on" in it.message && "tone=loud" in it.message
        })
    }

    @Test fun matchingTimingRowsRejectTheCombinedLongPressAndRepeat() {
        val errors = Validator.validate(original).errors
        assertTrue("A resolved face with both hold actions must be rejected by VAL-022: $errors", errors.any {
            it.rule == "VAL-022" && "timing" in it.where && "mode=on" in it.message && "tone=loud" in it.message
        })
    }

    @Test fun groupBindingOverridesCheckTheReplacementAndItsInheritedStateRows() {
        val replacement = original.buttons.single { it.id == "replacement" }
        val withBaseRepeat = original.copy(buttons = original.buttons - replacement + replacement.copy(
            bindings = replacement.stateVariants.single().bindings!!, stateVariants = emptyList()))
        for (ws in listOf(original, withBaseRepeat)) {
            val errors = Validator.validate(ws).errors
            assertTrue("The effective group variant key must be rejected by VAL-022: $errors", errors.any {
                it.rule == "VAL-022" && "derived" in it.where && "placed" in it.where
            })
        }
    }

    @Test fun agreeingAndExclusiveRowsStillResolveTheirSeparateFieldsAndTriggers() {
        val ws = validWorkspace()
        val compiled = Compiler.compile(ws) as CompileResult.Ok
        val keys = compiled.bundle.keyboard("board").groups.getValue("derived").keys.associateBy { it.column }
        val on = mapOf("mode" to "on", "tone" to "loud")
        val off = on + ("mode" to "off")
        assertEquals("copy", keys.getValue(0).face(on).presentation.symbol)
        assertEquals("#345678", keys.getValue(0).face(on).style.background)
        assertEquals(3f, keys.getValue(0).face(on).style.borderWidthDp, 0f)
        assertEquals("ico", keys.getValue(1).face(on).presentation.iconAssetId)
        assertEquals("pic", keys.getValue(1).face(off).presentation.imageAssetId)
        assertEquals(setOf(Trigger.TAP, Trigger.LONG_PRESS), keys.getValue(2).face(on).bindings.keys)
        assertEquals(setOf(Trigger.TAP, Trigger.REPEAT), keys.getValue(2).face(off).bindings.keys)
        assertEquals(setOf(Trigger.REPEAT), keys.getValue(3).face(on).bindings.keys)
    }

    @Test fun addingAnAmbiguousRowPreservesDraftHistoryAndPublishedKeyboard() {
        val valid = validWorkspace()
        val button = valid.buttons.single { it.id == "symbols" }
        val store = GenerationStore(tmp.root)
        store.saveDraft(Codec.encode(valid.copy(buttons = valid.buttons.map {
            if (it.id == button.id) it.copy(stateVariants = it.stateVariants.take(1)) else it
        })))
        val s = service(store)
        assertTrue(s.activate() is ActivateResult.Activated)
        assertTrue(s.setLabel(button.id, "History test", null) is EditResult.Applied)
        assertTrue(s.undo() is EditResult.Applied)
        val before = s.draftJson(); val redo = s.redoLabel(); val generation = store.activeGeneration()
        val second = original.buttons.single { it.id == button.id }.stateVariants.last()
        val result = s.addStateVariant(button.id, second)
        assertTrue("Ambiguous addition should be rejected before saving: $result", result is EditResult.Rejected)
        assertEquals(before, s.draftJson()); assertEquals(redo, s.redoLabel()); assertEquals(generation, store.activeGeneration())
        assertTrue(s.redo() is EditResult.Applied)
    }

    @Test fun rejectedImportsDoNotStageAssetsPayloadOrNewDraft() {
        val store = GenerationStore(tmp.root)
        var staged = 0
        val s = LocalConfigurationService(store, packPayloadStore = PackPayloadStore { _, _, _ -> staged++ }) { Templates.workspace() }
        val before = s.draftJson()
        val plain = checkNotNull(KeyboardPackages.export(original, "board"))
        val media = original.copy(assets = original.assets.map { if (it.id == "pic") it.copy(path = "user/test.png") else it })
        val mediaPackage = checkNotNull(KeyboardPackages.export(media, "board"))
        val png = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()
        val archive = KeyboardArchive.write(mediaPackage) { png } as KeyboardArchive.Written.Ok
        val pack = PackArchive.write("test.aggregate", "Aggregate", 1, "CC0", null, media,
            words = mapOf("en" to "word\t10\n"), assets = mapOf("pic" to ("test.png" to png)))
        val jsonResult = s.importKeyboard(KeyboardPackages.encode(plain))
        assertTrue("Plain import should reach strict validation: $jsonResult", jsonResult is ImportResult.Rejected &&
            jsonResult.report?.errors.orEmpty().any { it.rule == "VAL-024" })
        val zipResult = s.importKeyboardArchive(archive.bytes)
        assertTrue("ZIP import should reach strict validation: $zipResult", zipResult is ImportResult.Rejected &&
            zipResult.report?.errors.orEmpty().any { it.rule == "VAL-024" })
        val packResult = s.installPack(pack)
        assertTrue("Pack install should reach strict validation: $packResult", packResult is PackResult.Rejected &&
            packResult.report?.errors.orEmpty().any { it.rule == "VAL-024" })
        assertEquals(before, s.draftJson()); assertNull(store.activeGeneration()); assertFalse(s.canUndo()); assertEquals(0, staged)
        assertFalse(File(tmp.root, "assets").walkTopDown().any { it.isFile })
    }

    @Test fun verifiedPreviouslyPublishedFacesRecoverWithoutAuthorizingANewPublication() {
        val store = installCaptured(tmp.root)
        val derivative = File(tmp.root, "generations/1.json")
        val raw = captured.getValue("generations/1.source.json")
        assertTrue("Direct compiles must use strict admission", Compiler.compile(original) is CompileResult.Rejected)
        assertEquals(ActiveConfiguration.Source.ACTIVE, service(store).active().source)
        assertTrue(derivative.delete())
        val s = service(store)
        val active = s.active()
        assertEquals("Verified published source should rebuild its old generation", 1, active.generation)
        assertEquals(ActiveConfiguration.Source.ACTIVE, active.source)
        assertEquals(CompiledBundle.FORMAT, active.bundle.format)
        val keys = active.bundle.keyboard("board").groups.getValue("derived").keys.associateBy { it.column }
        val lines = captured.getValue("faces.jsonl").decodeToString().lineSequence().filter { it.isNotBlank() }.toList()
        assertEquals(16, lines.size)
        for (line in lines) {
            val row = Codec.json.parseToJsonElement(line).jsonObject
            val state = listOf("mode", "tone").associateWith { row.getValue(it).jsonPrimitive.content }
            val expected = Codec.json.decodeFromJsonElement(KeyFace.serializer(), row.getValue("face"))
            assertEquals(expected, keys.getValue(row.getValue("column").jsonPrimitive.int).face(state))
        }
        assertArrayEquals(captured.getValue("generations/1.json"), derivative.readBytes())
        assertArrayEquals(raw, File(tmp.root, "generations/1.source.json").readBytes())
        assertArrayEquals(captured.getValue("generations/1.source.sha256"), File(tmp.root, "generations/1.source.sha256").readBytes())
        val draftsBefore = s.draftJson()
        assertNull(s.draftFromActive())
        assertEquals(draftsBefore, s.draftJson()); assertFalse(s.canUndo())
        val check = s.saveDraftJson(raw.decodeToString()) as CheckResult.Checked
        assertTrue(check.report.errors.any { it.rule == "VAL-025" })
        assertTrue(s.activate() is ActivateResult.Invalid)
        assertEquals(1, store.activeGeneration())
    }

    @Test fun unpublishedPendingSourceNeverReceivesPublishedCompatibility() {
        val store = installCaptured(tmp.root)
        assertTrue(File(tmp.root, "ACTIVE").delete())
        assertTrue(File(tmp.root, "generations/1.json").delete())
        File(tmp.root, "generations/1.pending").writeText("")
        assertEquals(ActiveConfiguration.Source.BUILT_IN, service(store).active().source)
        assertFalse("A pending stage must not be recompiled", File(tmp.root, "generations/1.json").exists())
        assertTrue(store.retainedSources().isEmpty())
    }

    @Test fun activatedSourceMustMatchTheWorkspaceEvenIfDraftSyncValidatedAReplacement() {
        val store = installCaptured(tmp.root)
        val raw = captured.getValue("workspace.json").decodeToString()
        store.saveDraft(raw)
        val syncedBuiltIns = validWorkspace().copy(builtInVersion = 1)
        val s = LocalConfigurationService(store) { syncedBuiltIns }
        val blocked = File(tmp.root, ".workspace.json.tmp")
        assertTrue(blocked.mkdir())
        try {
            assertNotNull("Sync can produce a valid in-memory draft", s.draft().bundle)
            assertEquals("The failed sync write leaves the old invalid source on disk", raw, s.draftJson())
        } finally {
            assertTrue(blocked.delete())
        }
        assertTrue("A different in-memory workspace cannot authorize this publication", s.activate() is ActivateResult.Invalid)
        assertEquals(1, store.activeGeneration())
        assertFalse(File(tmp.root, "generations/2.source.json").exists())

        assertNotNull(s.draft().bundle) // The built-in sync can now write its validated source.
        val upgraded = s.draftJson()
        assertNotEquals(raw, upgraded)
        val expected = Compiler.compile((Codec.decode(upgraded) as Codec.Result.Ok).workspace) as CompileResult.Ok
        assertTrue(s.activate() is ActivateResult.Activated)
        assertEquals(upgraded, store.sourceOf(2))
        assertEquals(expected.hash, store.loadActive()!!.hash)
    }

    @Test fun startFromActiveCannotCopyRawAmbiguityThatOnlyBuiltInSyncWouldResolve() {
        val store = installCaptured(tmp.root)
        val syncedBuiltIns = validWorkspace().copy(builtInVersion = 1)
        val s = LocalConfigurationService(store) { syncedBuiltIns }
        val before = s.draftJson()
        assertEquals(1, s.active().generation)
        assertNull("The exact source in use must pass strict validation before replacing the draft", s.draftFromActive())
        assertEquals(before, s.draftJson()); assertFalse(s.canUndo())
    }

    @Test fun startFromActiveRefusesAnEmptyVerifiedSourceEvenWithAnIntactDerivative() {
        val store = installCaptured(tmp.root)
        val empty = "{\"schemaVersion\":3}"
        File(tmp.root, "generations/1.source.json").writeText(empty)
        File(tmp.root, "generations/1.source.sha256").writeText(Compiler.sha256(empty))
        val s = service(store)
        val before = s.draftJson()
        assertEquals("The intact derivative remains usable", 1, s.active().generation)
        assertNull("A draft must contain a strictly compilable source", s.draftFromActive())
        assertEquals(before, s.draftJson()); assertFalse(s.canUndo())
    }

    @Test fun unresolvedLegacyDraftKeepsItsOriginalBytesAndReportsTheConflicts() {
        val legacy = Codec.encode(original.copy(schemaVersion = 2))
        val store = GenerationStore(tmp.root)
        store.saveDraft(legacy)
        val s = service(store)
        val state = s.draft()
        assertNull("An ambiguous legacy draft requires author repair", state.bundle)
        assertTrue(state.report!!.errors.any { it.rule == "VAL-025" })
        assertEquals(legacy, s.draftJson()); assertFalse(s.canUndo())
    }

    @Test fun recoveryStillRejectsTamperedSourceAndErrorsTheOlderCompilerRejected() {
        val sourceDir = tmp.newFolder("source-errors")
        val store = installCaptured(sourceDir)
        assertTrue(File(sourceDir, "generations/1.json").delete())
        val source = File(sourceDir, "generations/1.source.json")
        source.appendText(" ")
        assertEquals(ActiveConfiguration.Source.BUILT_IN, service(store).active().source)
        val oldError = original.copy(buttons = original.buttons.map { b ->
            if (b.id == "timing") b.copy(bindings = listOf(Binding(Trigger.LONG_PRESS, "hold"), Binding(Trigger.REPEAT, "repeat"))) else b
        })
        val json = Codec.encode(oldError)
        source.writeText(json)
        File(sourceDir, "generations/1.source.sha256").writeText(Compiler.sha256(json))
        assertEquals("Existing VAL-022 must still block a rebuild", ActiveConfiguration.Source.BUILT_IN, service(store).active().source)
    }

    @Test fun draftRecoveryUsesTheActuallyLoadedFallbackAndLeavesThePointerInPlace() {
        val store = GenerationStore(tmp.root)
        val valid = validWorkspace()
        val first = Codec.encode(valid)
        val newer = valid.copy(keyboards = valid.keyboards.map { it.copy(name = "Newer") })
        store.activate(Compiler.compile(valid) as CompileResult.Ok, first)
        store.activate(Compiler.compile(newer) as CompileResult.Ok, Codec.encode(newer))
        File(tmp.root, "generations/2.json").appendText("bad")
        File(tmp.root, "generations/2.source.json").appendText("bad")
        val s = service(store)
        assertEquals(ActiveConfiguration.Source.FALLBACK, s.active().source)
        val restored = requireNotNull(s.draftFromActive()) { "Start from the keyboards in use should recover the actual fallback" }
        assertEquals(first, s.draftJson()); assertEquals(2, store.activeGeneration())
        assertEquals("The returned draft must describe the stored fallback source", valid, restored.workspace)
        assertEquals(s.active().bundle, restored.bundle)
    }
}
