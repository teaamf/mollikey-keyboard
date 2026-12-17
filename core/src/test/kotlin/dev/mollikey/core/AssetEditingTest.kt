package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.assets.AssetIngest
import dev.mollikey.core.assets.KeyboardArchive
import dev.mollikey.core.config.ActivateResult
import dev.mollikey.core.config.ArchiveExport
import dev.mollikey.core.config.EditResult
import dev.mollikey.core.config.ImportResult
import dev.mollikey.core.config.LocalConfigurationService
import dev.mollikey.core.model.*
import dev.mollikey.core.resolve.FeedbackCue
import dev.mollikey.core.runtime.KeyboardSession
import dev.mollikey.core.templates.Templates
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO

/**
 * Visual editor, Asset slice (D40): user files are checked from their bytes, copied into MolliKey's store and described
 * by asset records; sharing, replacing, copying and deleting follow the shared-object rules; and a dependency-closed
 * archive carries the files, verified on import, merged with the D34 rules and never activated.
 */
class AssetEditingTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun svc(dir: File = tmp.root) = LocalConfigurationService(GenerationStore(dir)) { Templates.workspace() }
    private fun LocalConfigurationService.ws() = draft().workspace!!
    private fun EditResult.ok(): EditResult.Applied = this as? EditResult.Applied ?: error("expected Applied, got $this")
    private fun stored(dir: File, path: String) = File(File(dir, "assets"), path)

    private fun png(w: Int = 8, h: Int = 8, rgb: Int = 0xFF0000): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until w) for (y in 0 until h) img.setRGB(x, y, rgb)
        return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
    }
    private fun wav(samples: Int = 800, tone: Int = 40): ByteArray {
        val data = ByteArray(samples * 2) { i -> if (i % 2 == 0) ((i / 2 % tone) * 600 and 0xFF).toByte() else ((i / 2 % tone) * 600 shr 8).toByte() }
        fun le(v: Int, n: Int) = ByteArray(n) { (v shr (8 * it)).toByte() }
        return "RIFF".toByteArray() + le(36 + data.size, 4) + "WAVEfmt ".toByteArray() + le(16, 4) + le(1, 2) + le(1, 2) +
            le(8000, 4) + le(16000, 4) + le(2, 2) + le(16, 2) + "data".toByteArray() + le(data.size, 4) + data
    }

    // --- Ingestion -------------------------------------------------------------------------------------------------

    @Test fun ingestionDecidesFromTheBytesAndEnforcesLimits() {
        val p = AssetIngest.check(png(30, 20)) as AssetIngest.Result.Accepted
        assertEquals(AssetType.IMAGE to "image/png", p.kind.type to p.kind.mimeType); assertEquals(30 to 20, p.width to p.height)
        assertEquals(AssetType.AUDIO, (AssetIngest.check(wav()) as AssetIngest.Result.Accepted).kind.type)
        // The reason matters, not only the refusal: an unsupported type must say so, not pose as a damaged image.
        // (Header parsing alone would also refuse these, as "damaged"; the first control run showed that layering.)
        fun reason(b: ByteArray) = (AssetIngest.check(b) as AssetIngest.Result.Refused).reason
        assertTrue("garbage named .png", reason("not an image at all".toByteArray()).startsWith("Not a supported"))
        val gif = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "gif", it) }.toByteArray()
        assertTrue("a real but unsupported format (GIF)", reason(gif).startsWith("Not a supported"))
        assertTrue("empty", AssetIngest.check(ByteArray(0)) is AssetIngest.Result.Refused)
        assertTrue("too large", (AssetIngest.check(png(2049, 4)) as AssetIngest.Result.Refused).reason.contains("2049"))
        val headerOverGarbage = png().copyOf(40)          // a valid header, then nothing decodable
        assertTrue("the platform decode check rejects a header over garbage",
            AssetIngest.check(headerOverGarbage) { _, b -> runCatching { ImageIO.read(ByteArrayInputStream(b)) != null }.getOrDefault(false) } is AssetIngest.Result.Refused)
        val mp4Video = ByteArray(32).also { "\u0000\u0000\u0000\u0018ftypisom".toByteArray().copyInto(it) }
        assertTrue("an MP4 video container is not accepted as audio", AssetIngest.check(mp4Video) is AssetIngest.Result.Refused)
    }

    /** Stands in for the platform's reading of a sound's length: a WAV's data size over its byte rate. */
    private fun wavLength(b: ByteArray): Long? = runCatching {
        fun le32(i: Int) = (0..3).sumOf { (b[i + it].toLong() and 0xFF) shl (8 * it) }
        le32(40) * 1000 / le32(28)
    }.getOrNull()

    /** A sound may be at most a minute long, as long as MolliKey records; the reason says how long it is. */
    @Test fun aSoundOverAMinuteIsRefusedSayingHowLongItIs() {
        val minute = wav(samples = 8000 * 60); val padded = wav(samples = 8000 * 60 + 400); val over = wav(samples = 8000 * 62)
        assertTrue("under the size limit, so length is what refuses it", over.size < AssetIngest.MAX_AUDIO_BYTES)
        assertTrue("exactly a minute is fine", AssetIngest.check(minute, soundLength = ::wavLength) is AssetIngest.Result.Accepted)
        assertTrue("a recording stopped at a minute, padded by its encoder, is fine", AssetIngest.check(padded, soundLength = ::wavLength) is AssetIngest.Result.Accepted)
        assertEquals("The sound is 62 seconds long; the limit is 1 minute",
            (AssetIngest.check(over, soundLength = ::wavLength) as AssetIngest.Result.Refused).reason)
        assertTrue("a length that can't be read is refused", (AssetIngest.check(wav(), soundLength = { null }) as AssetIngest.Result.Refused).reason.contains("length"))
        assertTrue("pictures aren't asked their length", AssetIngest.check(png(), soundLength = { error("not a sound") }) is AssetIngest.Result.Accepted)
        // Through the service: adding, replacing and pack installs all use the same check.
        val s = LocalConfigurationService(GenerationStore(tmp.root), soundLength = ::wavLength) { Templates.workspace() }
        assertTrue((s.addAsset("Long", over) as EditResult.Unavailable).message.contains("62 seconds"))
        val id = s.addAsset("Short", wav()).ok().createdId!!
        assertTrue((s.replaceAssetFile(id, over) as EditResult.Unavailable).message.contains("limit is 1 minute"))
    }

    /** Negative control: a picked file becomes a MolliKey-owned copy; the asset never refers to where it came from. */
    @Test fun anAddedFileIsCopiedIntoTheOwnedStore() {
        val s = svc(); val bytes = png()
        val id = s.addAsset("Red square", bytes).ok().createdId!!
        val a = s.ws().assets.single { it.id == id }
        assertTrue(a.path, a.path.matches(Regex("^user/[a-z0-9]+\\.png$")))
        assertEquals(AssetIngest.sha256(bytes), a.sha256)
        bytes.fill(0)                                       // the source changes after ingestion: the owned copy doesn't
        assertArrayEquals(png(), stored(tmp.root, a.path).readBytes())
        assertTrue(s.addAsset("Bad", "garbage".toByteArray()) is EditResult.Unavailable)
        assertEquals("a refused file leaves nothing behind", 1, File(tmp.root, "assets/user").listFiles()!!.size)
        val r = s.edit { it.copy(assets = it.assets + Asset("outside", AssetType.IMAGE, "image/png", "user/../../sdcard/x.png", sha256 = "0".repeat(64))) }
        assertTrue("a user path outside the owned store is refused", r is EditResult.Rejected && r.report.errors.any { it.rule == "VAL-028" || it.rule == "VAL-013" })
    }

    @Test fun aBlockedAssetWriteLeavesTheDraftAndSuggestsRetry() {
        val config = svc()
        val before = config.draftJson()
        val blocker = File(tmp.root, "assets").apply { writeText("Blocked test fixture") }
        val failure = config.addAsset("Test image", png()) as EditResult.Unavailable
        assertEquals("Could not save the file. Try again.", failure.message)
        assertEquals(before, config.draftJson())
        assertFalse(config.canUndo())
        assertTrue(blocker.delete())
        assertTrue(config.addAsset("Test image", png()) is EditResult.Applied)
    }

    // --- Sharing ---------------------------------------------------------------------------------------------------

    /** Negative control: replacing a shared file changes every user, not one; renaming edits the one record. */
    @Test fun replacingASharedFileChangesEveryUser() {
        val s = svc()
        val id = s.addAsset("Cat", png(rgb = 0x00FF00)).ok().createdId!!
        s.setButtonPresentation("key-q", "q", "", id, "").ok()
        s.setButtonPresentation("key-w", "w", "", id, "").ok()
        assertEquals("used by 2 keys", s.assetUsages().getValue(id).describe())
        val oldPath = s.ws().assets.single { it.id == id }.path
        s.replaceAssetFile(id, png(rgb = 0x0000FF)).ok()
        val a = s.ws().assets.single { it.id == id }
        assertEquals(AssetIngest.sha256(png(rgb = 0x0000FF)), a.sha256)
        for (k in listOf("key-q", "key-w")) assertEquals(k, id, s.ws().buttons.single { it.id == k }.presentation.imageAssetId)
        assertFalse("the old file is gone once nothing needs it", stored(tmp.root, oldPath).exists())
        assertTrue("a sound can't replace an image", s.replaceAssetFile(id, wav()) is EditResult.Unavailable)
        s.renameAsset(id, "Kitten").ok()
        assertEquals(1, s.ws().assets.count { it.name == "Kitten" })
    }

    /** Negative control: an independent copy has its own file and record; changing it leaves the original alone. */
    @Test fun anIndependentCopyIsSeparate() {
        val s = svc()
        val id = s.addAsset("Cat", png()).ok().createdId!!
        val copy = s.copyAsset(id).ok().createdId!!
        val (a, c) = s.ws().assets.single { it.id == id } to s.ws().assets.single { it.id == copy }
        assertNotEquals(a.path, c.path)
        s.replaceAssetFile(copy, png(rgb = 0x123456)).ok()
        assertEquals(AssetIngest.sha256(png()), s.ws().assets.single { it.id == id }.sha256)
    }

    /** Negative control: a referenced asset can't be deleted; once unreferenced, record and file both go. */
    @Test fun deletingIsRefusedWhileReferenced() {
        val s = svc()
        val id = s.addAsset("Cat photo", png()).ok().createdId!!
        s.setButtonPresentation("key-q", "q", "", id, "").ok()
        s.setInteractionBinding("key-w", Trigger.LONG_PRESS, Effect.DeliverAsset("", id)).ok()
        assertEquals(EditResult.Unavailable("Can't delete 'Cat photo': used by 1 key and 1 action"), s.deleteAsset(id))
        val path = s.ws().assets.single { it.id == id }.path
        s.setButtonPresentation("key-q", "q", "", "", "").ok()
        s.removeInteractionBinding("key-w", Trigger.LONG_PRESS).ok()
        s.edit { ws -> ws.copy(effects = ws.effects.filterNot { it is Effect.DeliverAsset && it.assetId == id }) }.ok()
        s.deleteAsset(id).ok()
        assertTrue(s.ws().assets.none { it.id == id }); assertFalse(stored(tmp.root, path).exists())
    }

    /** Negative control: the asset a key shows and the asset its action delivers are separate references. */
    @Test fun theShownAssetAndTheDeliveredAssetAreIndependent() {
        val s = svc()
        val thumb = s.addAsset("Thumbnail", png(4, 4)).ok().createdId!!
        val full = s.addAsset("Full", png(64, 64)).ok().createdId!!
        s.setInteractionBinding("key-q", Trigger.LONG_PRESS, Effect.DeliverAsset("", full)).ok()
        val effectsBefore = s.ws().effects
        s.setButtonPresentation("key-q", "q", "", thumb, "").ok()
        assertEquals("changing what the key shows leaves what it delivers", effectsBefore, s.ws().effects)
        val shown = s.ws().buttons.single { it.id == "key-q" }.presentation
        s.setInteractionBinding("key-q", Trigger.LONG_PRESS, Effect.DeliverAsset("", thumb)).ok()
        assertEquals("changing what it delivers leaves what it shows", shown, s.ws().buttons.single { it.id == "key-q" }.presentation)
    }

    // --- Archives ----------------------------------------------------------------------------------------------------

    private fun prepared(): Pair<LocalConfigurationService, Pair<String, String>> {
        val s = svc()
        val img = s.addAsset("Red", png()).ok().createdId!!
        val snd = s.addAsset("Beep", wav()).ok().createdId!!
        s.setButtonPresentation("key-q", "q", "", img, "").ok()
        s.setButtonFeedbackOverride("key-q", FeedbackProfile(sound = true, soundAssetId = snd)).ok()
        return s to (img to snd)
    }
    private fun archive(s: LocalConfigurationService) = (s.exportKeyboardArchive("english") as ArchiveExport.Exported).bytes
    private fun entries(zip: ByteArray) = LinkedHashMap<String, ByteArray>().also { m ->
        ZipInputStream(ByteArrayInputStream(zip)).use { z -> while (true) { val e = z.nextEntry ?: break; m[e.name] = z.readBytes() } } }
    private fun zipOf(entries: Map<String, ByteArray>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } } }.toByteArray()

    /** The owner's chain in core: export with the files, import into a fresh store, same content, never activated. */
    @Test fun anArchiveCarriesItsFilesAndImportsThemIntact() {
        val (s, ids) = prepared()
        val zip = archive(s)
        val e = entries(zip)
        assertEquals(setOf("manifest.json", "configuration.json"), e.keys.filterNot { it.startsWith("assets/") }.toSet())
        assertEquals("both owned files are packaged", 2, e.keys.count { it.startsWith("assets/") })

        val fresh = tmp.newFolder("fresh")
        val t = svc(fresh); t.resetDraft()
        val activeBefore = t.active().generation
        val r = t.importKeyboardArchive(zip) as ImportResult.Imported
        assertEquals("never activated", activeBefore, t.active().generation)
        val kb = t.ws().keyboards.single { it.id == r.keyboardId }
        assertNotNull(kb)
        for (id in listOf(ids.first, ids.second)) {
            val mine = s.ws().assets.single { it.id == id }
            val theirs = t.ws().assets.single { it.sha256 == mine.sha256 && it.name == mine.name }
            assertArrayEquals(stored(tmp.root, mine.path).readBytes(), stored(fresh, theirs.path).readBytes())
        }
        assertTrue(t.activate() is ActivateResult.Activated)
    }

    @Test fun aBlockedArchiveDraftWriteCleansUpFilesAndCanBeRetried() {
        val (source, _) = prepared()
        val zip = archive(source)
        val destination = tmp.newFolder("blocked-import")
        val config = svc(destination)
        val before = config.draftJson()
        val blocker = File(destination, ".workspace.json.tmp")
        assertTrue(blocker.mkdir())
        val refused = config.importKeyboardArchive(zip) as ImportResult.Unavailable
        assertEquals("Could not save this keyboard. Try importing the file again.", refused.message)
        assertEquals(before, config.draftJson())
        assertFalse(config.canUndo())
        assertTrue(File(destination, "assets/user").listFiles().orEmpty().isEmpty())
        assertTrue(blocker.delete())
        assertTrue(config.importKeyboardArchive(zip) is ImportResult.Imported)
        assertEquals(2, File(destination, "assets/user").listFiles().orEmpty().size)
    }

    /** Negative controls: missing, damaged, unlisted and escaping files are refused, and nothing is stored or merged. */
    @Test fun aDamagedArchiveIsRefusedWholly() {
        val (s, _) = prepared()
        val e = entries(archive(s))
        val asset = e.keys.first { it.startsWith("assets/") }
        val fresh = tmp.newFolder("fresh2"); val t = svc(fresh)
        val before = t.draftJson()
        fun refused(m: Map<String, ByteArray>, why: String) {
            val r = t.importKeyboardArchive(zipOf(m))
            assertTrue("$why: $r", r is ImportResult.Rejected)
            assertEquals(before, t.draftJson())
            assertTrue("$why: nothing stored", File(fresh, "assets/user").listFiles().isNullOrEmpty())
        }
        refused(e - asset, "missing file")
        refused(e + (asset to e.getValue(asset).copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }), "damaged file")
        refused(e + ("assets/extra.png" to png()), "unlisted file")
        refused(e + ("../escape.txt" to "x".toByteArray()), "an entry outside the package")
    }

    /** Collisions follow D34 for assets too: same content reused, different content renamed with its references, no dedup. */
    @Test fun assetCollisionsFollowThePackageRules() {
        val (s, ids) = prepared()
        val zip = archive(s)
        val again = s.importKeyboardArchive(zip) as ImportResult.Imported
        val files = File(tmp.root, "assets/user").listFiles()!!.size
        assertTrue("the same assets are reused, not stored again", s.ws().assets.count { it.id == ids.first } == 1)
        assertEquals(2, files)
        assertTrue(again.reused > 0)

        // Same id, different content: renamed, and the importing key refers to the renamed asset.
        val other = svc(tmp.newFolder("other")); other.resetDraft()
        val clash = other.addAsset("Red", png(rgb = 0x00FFFF)).ok().createdId!!
        assertEquals(ids.first, clash)
        val r = other.importKeyboardArchive(zip) as ImportResult.Imported
        val importedKey = other.ws().keyboards.single { it.id == r.keyboardId }
        val shownBy = other.ws().assets.single { it.sha256 == AssetIngest.sha256(png()) }
        assertNotEquals(clash, shownBy.id)
        assertTrue("references follow the rename", other.ws().buttons.any { it.presentation.imageAssetId == shownBy.id })
        assertNotNull(importedKey)

        // Different ids, identical bytes: both kept.
        val twin = s.addAsset("Red twin", png()).ok().createdId!!
        assertEquals(2, s.ws().assets.count { it.sha256 == AssetIngest.sha256(png()) && (it.id == twin || it.id == ids.first) })
    }

    /** The runtime gets resolved assets from the compiled bundle: no configuration lookup per press. */
    @Test fun pressFeedbackHandsTheResolvedAssetToThePlatform() {
        val (s, ids) = prepared()
        var got: Asset? = null
        val platform = object : FakePlatform() { override fun feedback(cue: FeedbackCue, soundAsset: Asset?) { got = soundAsset } }
        val session = KeyboardSession(s.draft().bundle!!, "english", FakeEditor(), platform)
        session.pressFeedback(session.activeGroup.keys.first { it.buttonId == "key-q" })
        assertEquals(ids.second, got?.id)
        assertTrue(got!!.path.startsWith("user/"))
    }
}
