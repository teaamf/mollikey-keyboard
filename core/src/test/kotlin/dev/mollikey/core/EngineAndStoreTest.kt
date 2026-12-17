package dev.mollikey.core

import dev.mollikey.core.activation.GenerationStore
import dev.mollikey.core.compile.CompileResult
import dev.mollikey.core.compile.Compiler
import dev.mollikey.core.language.Graphemes
import dev.mollikey.core.language.HangulInput
import dev.mollikey.core.language.RomajiInput
import dev.mollikey.core.model.Button
import dev.mollikey.core.model.Codec
import dev.mollikey.core.model.Group
import dev.mollikey.core.model.Keyboard
import dev.mollikey.core.model.Trigger
import dev.mollikey.core.runtime.GestureRecognizer
import dev.mollikey.core.runtime.GestureRecognizer.Output
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class GestureTest {
    private val g = GestureRecognizer()
    private val t = dev.mollikey.core.resolve.TimingResolver.run { resolve(Keyboard("k", groupIds = listOf("g")), Group("g", layoutId = "l", placements = emptyList()), Button("b")).value }
    private val tapOnly = setOf(Trigger.TAP)
    private val tapLong = setOf(Trigger.TAP, Trigger.LONG_PRESS)
    private val tapRepeat = setOf(Trigger.TAP, Trigger.REPEAT)

    @Test fun tap() { g.down("k", tapOnly, t, 0f, 0f, 0); assertEquals(Output.Fire(Trigger.TAP), g.up(2f, 1f, 80, true)) }
    @Test fun unboundLongPressDoesNotDelayTap() {
        g.down("k", tapOnly, t, 0f, 0f, 0); assertNull(g.nextDeadline()); assertEquals(Output.None, g.tick(2000))
        assertEquals(Output.Fire(Trigger.TAP), g.up(0f, 0f, 2000, true))
    }
    @Test fun longPressFiresOnceThenReleaseReportsPosition() {
        g.down("k", tapLong, t, 0f, 0f, 0)
        assertEquals(450L, g.nextDeadline())
        assertEquals(Output.None, g.tick(449)); assertEquals(Output.Fire(Trigger.LONG_PRESS), g.tick(450)); assertEquals(Output.None, g.tick(900))
        assertEquals(Output.ReleasedAt(30f, -40f), g.up(30f, -40f, 1000, false))
    }
    @Test fun movementCancelsLongPress() { g.down("k", tapLong, t, 0f, 0f, 0); g.move(20f, 0f); assertEquals(Output.None, g.tick(600)); assertNull(g.nextDeadline()) }
    @Test fun releaseAtTheLongPressDeadlineSurvivesADelayedTimer() {
        for (elapsed in listOf(450L, 1200L)) {
            g.down("k", tapLong, t, 0f, 0f, 0)
            // The host has not delivered tick: UP must use elapsed time rather than silently become TAP.
            assertEquals(Output.Fire(Trigger.LONG_PRESS), g.up(0f, 0f, elapsed, true))
            assertEquals(Output.None, g.tick(elapsed + 1))
            assertEquals(Output.None, g.up(0f, 0f, elapsed + 2, true))
            assertNull(g.nextDeadline())
        }
    }
    @Test fun releaseBeforeTheLongPressDeadlineStillTaps() {
        g.down("k", tapLong, t, 0f, 0f, 0)
        assertEquals(Output.Fire(Trigger.TAP), g.up(0f, 0f, 449, true))
    }
    @Test fun aDelayedLongPressDoesNotOverrideMovementOutsideReleaseOrCancel() {
        g.down("k", tapLong, t, 0f, 0f, 0); g.move(20f, 0f); g.move(0f, 0f)
        assertEquals(Output.Fire(Trigger.TAP), g.up(0f, 0f, 1200, true))
        g.down("k", tapLong, t, 0f, 0f, 0)
        assertEquals(Output.Fire(Trigger.TAP), g.up(20f, 0f, 1200, true)) // final displacement, no MOVE delivered
        g.down("k", tapLong, t, 0f, 0f, 0)
        assertEquals(Output.Cancelled, g.up(0f, 0f, 1200, false))
        g.down("k", tapLong, t, 0f, 0f, 0); g.cancel()
        assertEquals(Output.None, g.up(0f, 0f, 1200, true))
        g.down("k", tapLong + Trigger.SWIPE_RIGHT, t, 0f, 0f, 0)
        assertEquals(Output.Fire(Trigger.SWIPE_RIGHT), g.up(60f, 0f, 1200, true))
    }
    @Test fun swipeOnlyWhenBound() {
        g.down("k", setOf(Trigger.TAP, Trigger.SWIPE_UP), t, 0f, 0f, 0); assertEquals(Output.Fire(Trigger.SWIPE_UP), g.up(0f, -60f, 100, false))
        g.down("k", tapOnly, t, 0f, 0f, 0); assertEquals(Output.Cancelled, g.up(0f, -60f, 100, false))
    }
    @Test fun releaseOutsideCancels() { g.down("k", tapOnly, t, 0f, 0f, 0); assertEquals(Output.Cancelled, g.up(20f, 0f, 90, false)) }
    @Test fun doubleTap() {
        val b = setOf(Trigger.TAP, Trigger.DOUBLE_TAP)
        g.down("k", b, t, 0f, 0f, 0); assertEquals(Output.Fire(Trigger.TAP), g.up(0f, 0f, 50, true))
        g.down("k", b, t, 0f, 0f, 150); assertEquals(Output.Fire(Trigger.DOUBLE_TAP), g.up(0f, 0f, 200, true))
        g.down("k", b, t, 0f, 0f, 1000); assertEquals(Output.Fire(Trigger.TAP), g.up(0f, 0f, 1050, true))
    }

    /** REPEAT: none before the initial delay; then one per interval; release after repeating fires no TAP. */
    @Test fun repeatFiresAfterDelayThenAtIntervalAndSuppressesTap() {
        g.down("k", tapRepeat, t, 0f, 0f, 0)
        assertEquals(400L, g.nextDeadline())
        assertEquals(Output.None, g.tick(399))
        val fired = (400L..1000L step 10).count { g.tick(it) == Output.Fire(Trigger.REPEAT) }
        assertEquals(1 + (1000 - 400) / 60, fired)                // at 400, 460, …, 1000 → 11
        assertEquals(Output.None, g.up(0f, 0f, 1005, true))       // no extra TAP
        assertNull(g.nextDeadline())
    }
    @Test fun shortPressOnRepeatKeyIsATap() {
        g.down("k", tapRepeat, t, 0f, 0f, 0); assertEquals(Output.None, g.tick(200))
        assertEquals(Output.Fire(Trigger.TAP), g.up(0f, 0f, 250, true))
    }
    @Test fun lateHostNeverBurstsRepeats() {
        g.down("k", tapRepeat, t, 0f, 0f, 0)
        assertEquals(Output.Fire(Trigger.REPEAT), g.tick(2000))    // host was very late
        assertEquals(Output.None, g.tick(2001))
        assertEquals(2060L, g.nextDeadline())
    }
    @Test fun movementDoesNotStopRepeatButCancelDoes() {
        g.down("k", tapRepeat, t, 0f, 0f, 0); g.move(30f, 0f)
        assertEquals(Output.Fire(Trigger.REPEAT), g.tick(400))
        g.cancel(); assertNull(g.nextDeadline()); assertEquals(Output.None, g.tick(460))
    }

    @Test fun dragStepsTrackRemaindersAndOppositeDistancesBeforeRelease() {
        val left = Trigger.DRAG_STEP_LEFT
        val right = Trigger.DRAG_STEP_RIGHT
        g.down("letter a", tapOnly + setOf(left, right, Trigger.SWIPE_DOWN), t, 0f, 0f, 0, mapOf(right to 12f, left to 10f))
        assertEquals(Output.None, g.move(6f, 0f))
        assertEquals(Output.DragSteps(right, 2), g.move(28f, 0f))
        assertEquals(Output.None, g.move(16f, 90f))
        assertEquals(Output.DragSteps(left, 1), g.move(13f, 90f))
        assertEquals(Output.None, g.up(13f, 90f, 100, true))
    }

    @Test fun aClaimedVerticalDragCancelsTimersAndUsesTheLastUpSampleOnce() {
        val down = Trigger.DRAG_STEP_DOWN
        g.down("letter a", tapLong + setOf(down, Trigger.SWIPE_DOWN), t, 0f, 0f, 0)
        assertEquals(Output.DragSteps(down, 1), g.move(2f, 16f))
        assertNull(g.nextDeadline())
        assertEquals(Output.None, g.tick(1000))
        assertEquals(Output.DragSteps(down, 1), g.up(2f, 25f, 1100, false))
        assertEquals(Output.None, g.up(2f, 25f, 1101, false))
    }

    @Test fun aStartedHoldOrRepeatPreventsDistanceSteps() {
        val step = Trigger.DRAG_STEP_RIGHT
        g.down("k", tapLong + step, t, 0f, 0f, 0)
        assertEquals(Output.Fire(Trigger.LONG_PRESS), g.tick(450))
        assertEquals(Output.None, g.move(40f, 0f))
        assertEquals(Output.ReleasedAt(40f, 0f), g.up(40f, 0f, 900, true))
        g.down("k", tapRepeat + step, t, 0f, 0f, 1000)
        assertEquals(Output.Fire(Trigger.REPEAT), g.tick(1400))
        assertEquals(Output.None, g.move(40f, 0f))
        assertEquals(Output.None, g.up(40f, 0f, 1410, true))
    }

    @Test fun releasingWithinSlopAfterTheHoldDeadlineCannotStartAShortDrag() {
        val gesture = GestureRecognizer()
        val shortDrag = Trigger.DRAG_STEP_RIGHT
        gesture.down("a", setOf(Trigger.TAP, Trigger.LONG_PRESS, shortDrag), t, 0f, 0f, 0,
            mapOf(shortDrag to 1f))
        assertEquals(GestureRecognizer.Output.Fire(Trigger.LONG_PRESS), gesture.up(2f, 0f, 460, true))
    }

    @Test fun pointerSampleTimeArbitratesAShortDragAgainstAQueuedHold() {
        val right = Trigger.DRAG_STEP_RIGHT
        val bindings = tapLong + right
        g.down("a", bindings, t, 0f, 0f, 0, mapOf(right to 1f))
        assertEquals(Output.Fire(Trigger.LONG_PRESS), g.move(2f, 0f, 460))
        assertEquals(Output.None, g.tick(470))

        g.down("a", bindings, t, 0f, 0f, 500, mapOf(right to 1f))
        assertEquals(Output.DragSteps(right, 2), g.move(2f, 0f, 949))
        assertEquals(Output.DragSteps(right, 2), g.move(4f, 0f, 960))
        assertEquals(Output.None, g.tick(970))
    }

    @Test fun aLateReleaseWithoutADragStepStillCancelsOutsideOrRunsABoundSwipe() {
        val bindings = tapLong + setOf(Trigger.DRAG_STEP_RIGHT, Trigger.SWIPE_RIGHT)
        val shortSwipe = t.copy(swipeMinDp = 5f)
        g.down("a", bindings, shortSwipe, 0f, 0f, 0)
        assertEquals(Output.Cancelled, g.up(2f, 0f, 460, false))
        g.down("a", bindings, shortSwipe, 0f, 0f, 500)
        assertEquals(Output.Fire(Trigger.SWIPE_RIGHT), g.up(6f, 0f, 960, true))
    }

    @Test fun anExactMultipleOfADecimalDistanceDoesNotLoseItsLastStep() {
        val right = Trigger.DRAG_STEP_RIGHT
        for ((distance, threshold, crossings) in listOf(Triple(4.4f, 13.2f, 3), Triple(1.07f, 7.49f, 7), Triple(1.2f, 63.6f, 53))) {
            g.down("a", tapOnly + right, t, 0f, 0f, 0, mapOf(right to distance))
            assertEquals(Output.DragSteps(right, crossings - 1), g.move(threshold - 0.001f, 0f, 20))
            assertEquals(Output.DragSteps(right, 1), g.move(threshold, 0f, 30))
            assertEquals(Output.None, g.up(threshold, 0f, 60, true))
        }
    }

    @Test fun anUnboundDirectionAndACancelledDragCannotDispatchAStep() {
        val step = Trigger.DRAG_STEP_RIGHT
        g.down("first", tapRepeat + step, t, 0f, 0f, 0)
        assertEquals(Output.None, g.move(-25f, 0f))
        assertEquals(Output.DragSteps(step, 1), g.move(15f, 0f))
        assertEquals(Output.None, g.tick(400))
        assertEquals(Output.Cancelled, g.cancel())
        assertEquals(Output.None, g.up(65f, 0f, 410, true))
        g.down("second", tapOnly + step, t, 60f, 0f, 430)
        assertEquals(Output.Fire(Trigger.TAP), g.up(63f, 0f, 460, true))
    }
}

class LanguageTest {
    @Test fun romajiRules() {
        fun conv(s: String) = RomajiInput().run { token(s); finish() }
        assertEquals("かな", conv("kana")); assertEquals("しんぶん", conv("shinbun")); assertEquals("きって", conv("kitte"))
        assertEquals("きゃ", conv("kya")); assertEquals("ん", conv("n")); assertEquals("こんや", conv("kon'ya")); assertEquals("らーめん", conv("ra-menn"))
        assertEquals("カタカナ", RomajiInput(katakana = true).run { token("katakana"); finish() })
    }
    @Test fun romajiBackspaceKeepsRawCandidateInSync() {
        val r = RomajiInput(); r.token("kashi")
        assertTrue(r.backspace())
        assertEquals("か", r.composing)
        assertEquals(listOf("か", "カ", "ka"), r.candidates)
        r.token("nn"); assertTrue(r.backspace()); assertEquals("か", r.composing)
    }

    @Test fun romajiBackspace() { val r = RomajiInput(); r.token("kak"); assertTrue(r.backspace()); assertEquals("か", r.composing); r.backspace(); assertFalse(r.backspace()) }
    @Test fun hangulSplitsCompoundFinal() {
        val h = HangulInput(); val out = h.token("ㄷㅏㄹㄱㅏ") + h.finish()
        assertEquals("달가", out)
        val h2 = HangulInput(); assertEquals("값", h2.token("ㄱㅏㅂㅅ") + h2.finish())
        val h3 = HangulInput(); assertEquals("과", h3.token("ㄱㅗㅏ") + h3.finish())
    }
    @Test fun graphemes() {
        assertEquals(1, Graphemes.lastClusterLength("ab"))
        assertEquals(2, Graphemes.lastClusterLength("é"))
        assertEquals("👍🏽".length, Graphemes.lastClusterLength("a👍🏽"))
        assertEquals("👩‍💻".length, Graphemes.lastClusterLength("x👩‍💻"))
        assertEquals("🇵🇹".length, Graphemes.lastClusterLength("🇵🇹🇵🇹"))
        assertEquals(1, Graphemes.lastClusterLength("你"))
        assertEquals(0, Graphemes.lastClusterLength(""))
    }

    /** Harder cases from the earlier attempts' test vectors (Unicode UAX #29): one delete removes one visible character. */
    @Test fun graphemesHardCases() {
        assertEquals("CR LF is one character (GB3)", 2, Graphemes.lastClusterLength("a\r\n"))
        assertEquals("a lone LF", 1, Graphemes.lastClusterLength("a\n"))
        assertEquals("keycap", "1️⃣".length, Graphemes.lastClusterLength("x1️⃣"))
        assertEquals("flag of England (tag sequence)", "🏴󠁧󠁢󠁥󠁮󠁧󠁿".length, Graphemes.lastClusterLength("a🏴󠁧󠁢󠁥󠁮󠁧󠁿"))
        assertEquals("family with skin tones", "👨🏽‍👩🏽‍👧".length, Graphemes.lastClusterLength("x👨🏽‍👩🏽‍👧"))
        assertEquals("an odd regional indicator stands alone", 2, Graphemes.lastClusterLength("🇵🇹🇵"))
        // Hangul written as conjoining jamo (GB6–GB8): L V T is one syllable; LV + T too.
        assertEquals("L V T", 3, Graphemes.lastClusterLength("a한"))
        assertEquals("LV syllable + T", 2, Graphemes.lastClusterLength("a한"))
        assertEquals("two precomposed syllables are two characters", 1, Graphemes.lastClusterLength("한글"))
        assertEquals("L L V", 3, Graphemes.lastClusterLength("ᄀ가"))
    }
}

class GenerationStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ok get() = Compiler.compile(Fixtures.builtIn) as CompileResult.Ok
    private val small get() = Compiler.compile(Fixtures.minimal()) as CompileResult.Ok

    @Test fun activateAndLoad() {
        val store = GenerationStore(tmp.root)
        assertNull(store.loadActive())
        val n = store.activate(ok)
        val loaded = store.loadActive()!!
        assertEquals(n, loaded.generation); assertEquals(ok.hash, loaded.hash); assertFalse(loaded.fellBack)
    }

    @Test fun corruptActiveFallsBackToPreviousVerified() {
        val store = GenerationStore(tmp.root)
        val first = store.activate(small); val second = store.activate(ok)
        File(tmp.root, "generations/$second.json").appendText("x") // corruption
        val loaded = store.loadActive()!!
        assertEquals(first, loaded.generation); assertTrue(loaded.fellBack)
    }

    @Test fun interruptedActivationKeepsOldGeneration() {
        val store = GenerationStore(tmp.root)
        val first = store.activate(small)
        // Simulate a crash after writing the new generation's json but before its hash / ACTIVE switch.
        File(tmp.root, "generations/${first + 1}.json").writeText(ok.json.take(100))
        assertEquals(first, store.loadActive()!!.generation)
        // A later activation still succeeds and skips the broken number safely.
        val next = store.activate(ok); assertEquals(next, store.loadActive()!!.generation)
    }

    @Test fun missingOrGarbageActivePointer() {
        val store = GenerationStore(tmp.root)
        val n = store.activate(ok)
        File(tmp.root, "ACTIVE").writeText("garbage"); assertEquals(n, store.loadActive()!!.generation)
        File(tmp.root, "ACTIVE").delete(); assertEquals(n, store.loadActive()!!.generation)
    }

    @Test fun failedFirstPointerWriteNeverPublishesTheStagedGeneration() {
        val store = GenerationStore(tmp.root)
        val blocker = File(tmp.root, ".ACTIVE.tmp")
        assertTrue(blocker.mkdir())
        assertThrows(IOException::class.java) { store.activate(small) }
        assertTrue("The derivative was written before the pointer failed", File(tmp.root, "generations/1.json").isFile)
        assertNull("A failed activation must not supply the first live generation", GenerationStore(tmp.root).loadActive())

        assertTrue(blocker.delete())
        val published = store.activate(ok)
        assertEquals(2, published)
        assertEquals(published, GenerationStore(tmp.root).loadActive()!!.generation)
        File(tmp.root, "generations/2.json").appendText("corrupt")
        assertNull("The abandoned first generation is not a fallback", GenerationStore(tmp.root).loadActive())
    }

    @Test fun recoveryFromAReadFailureUsesPublicationsAndExcludesUnmarkedStages() {
        val store = GenerationStore(tmp.root)
        val previous = store.activate(small)
        val latest = store.activate(ok)
        val gens = File(tmp.root, "generations")
        val abandoned = latest + 1
        File(gens, "$abandoned.json").writeText(ok.json)
        File(gens, "$abandoned.sha256").writeText(ok.hash)
        val pointer = File(tmp.root, "ACTIVE")
        pointer.writeBytes(byteArrayOf(-1, -1))
        assertTrue(File(gens, "$abandoned.pending").createNewFile())
        assertEquals(latest, GenerationStore(tmp.root).loadActive()!!.generation)
        assertTrue(File(gens, "$abandoned.pending").delete())
        assertTrue(pointer.delete())
        assertTrue(pointer.mkdir())
        assertEquals(latest, GenerationStore(tmp.root).loadActive()!!.generation)
        File(gens, "$latest.json").appendText("corrupt")
        assertEquals(previous, GenerationStore(tmp.root).loadActive()!!.generation)
    }

    @Test fun aFailedPublicationReceiptDoesNotHideACompletedGenerationFromLegacyRecovery() {
        val store = GenerationStore(tmp.root)
        store.activate(small)
        val gens = File(tmp.root, "generations")
        assertTrue(File(gens, ".2.published.tmp").mkdir())
        val newest = store.activate(ok)
        assertFalse(File(gens, "$newest.published").exists())
        val pointer = File(tmp.root, "ACTIVE")
        pointer.writeText("garbage")
        assertEquals(newest, GenerationStore(tmp.root).loadActive()!!.generation)
        assertTrue(pointer.delete())
        assertEquals(newest, GenerationStore(tmp.root).loadActive()!!.generation)
    }

    @Test fun aPresentUnreadableSourceHashCannotVouchForChangedSource() {
        val store = GenerationStore(tmp.root)
        val original = Codec.encode(Fixtures.minimal())
        val generation = store.activate(small, original)
        val gens = File(tmp.root, "generations")
        val hash = File(gens, "$generation.source.sha256")
        val goodHash = hash.readText()
        assertTrue(hash.delete())
        assertTrue(hash.mkdir())
        File(gens, "$generation.source.json").writeText(original + "\n")
        assertNull(store.sourceOf(generation))
        assertThrows(IOException::class.java) { store.retainedSources() }
        assertTrue(hash.delete())
        hash.writeText(goodHash)
        File(gens, "$generation.source.json").writeText(original)
        assertEquals(listOf(original), store.retainedSources())
    }

    @Test fun aSourceLessGenerationCanStillRunButItsPayloadReferencesAreUnknown() {
        val store = GenerationStore(tmp.root)
        val source = Codec.encode(Fixtures.minimal())
        val generation = store.activate(small, source)
        val gens = File(tmp.root, "generations")
        assertTrue(File(gens, "$generation.source.json").delete())
        assertTrue(File(gens, "$generation.source.sha256").delete())
        val restarted = GenerationStore(tmp.root)
        assertEquals(generation, restarted.loadActive()!!.generation)
        assertThrows(IOException::class.java) { restarted.retainedSources() }
    }

    @Test fun publishingLaterDoesNotMakeAnAbandonedGenerationEligibleForRecovery() {
        val store = GenerationStore(tmp.root)
        val staged = ok
        val gens = File(tmp.root, "generations")
        val stagedSource = Codec.encode(Fixtures.builtIn)
        val currentSource = Codec.encode(Fixtures.minimal())
        val previous = store.activate(small, sourceJson = currentSource)
        // An older version could leave a verified derivative without writing its pointer or a pending marker.
        File(gens, "2.json").writeText(staged.json)
        File(gens, "2.sha256").writeText(staged.hash)
        File(gens, "2.source.json").writeText(stagedSource)
        File(gens, "2.source.sha256").writeText(Compiler.sha256(stagedSource))
        val blocker = File(tmp.root, ".ACTIVE.tmp")
        assertTrue(blocker.mkdir())
        assertThrows(IOException::class.java) { store.activate(small, sourceJson = currentSource) }

        // Emulate a successful pointer switch followed immediately by process death, before post-publish cleanup.
        File(tmp.root, "ACTIVE").writeText("3")
        val restarted = GenerationStore(tmp.root)
        assertEquals("The pointer alone authorizes its selected pending generation", 3, restarted.loadActive()!!.generation)
        assertEquals("Pack retention includes only the eligible sources", listOf(currentSource, currentSource), restarted.retainedSources())
        File(gens, "3.json").appendText("corrupt")
        assertEquals("An older abandoned stage is never the fallback", previous, restarted.loadActive()!!.generation)

        File(gens, "3.json").writeText(small.json)
        assertTrue(blocker.delete())
        assertEquals(4, restarted.activate(ok, sourceJson = stagedSource))
        assertEquals("The former pending generation remains a retained predecessor", listOf(stagedSource, currentSource), restarted.retainedSources())
        File(gens, "4.json").appendText("corrupt")
        assertEquals("The formerly pending generation can now recover as a predecessor", 3, GenerationStore(tmp.root).loadActive()!!.generation)
    }

    @Test fun everythingCorruptMeansBuiltInFallback() {
        val store = GenerationStore(tmp.root)
        val n = store.activate(ok)
        File(tmp.root, "generations/$n.sha256").writeText("0".repeat(64))
        assertNull(store.loadActive())
    }

    @Test fun keepsTwoNewestGenerations() {
        val store = GenerationStore(tmp.root)
        repeat(4) { store.activate(small) }
        assertEquals(setOf("3.json", "4.json"), File(tmp.root, "generations").list()!!.filter { it.endsWith(".json") }.toSet())
    }

    @Test fun draftRoundTrip() {
        val store = GenerationStore(tmp.root); store.saveDraft("{}"); assertEquals("{}", store.loadDraft())
    }
}

/**
 * CORE-001 enforced mechanically: runtime, compiler, resolution, validation and language code may not contain
 * any configuration id as a string literal (ids live in configuration and templates only).
 */
class ArchitectureTest {
    @Test fun genericCodeNeverMentionsConfigurationIds() {
        val ws = Fixtures.builtIn
        val ids = (ws.buttons.map { it.id } + ws.groups.map { it.id } + ws.keyboards.map { it.id } + ws.states.map { it.id } +
            ws.effects.map { it.id } + ws.groupVariants.map { it.id }).filter { it.length > 2 }.toSet() - setOf("default")
        val src = File("src/main/kotlin/dev/mollikey/core")
        val generic = src.walkTopDown().filter { it.isFile && it.extension == "kt" && "templates" !in it.path }.toList()
        assertTrue(generic.isNotEmpty())
        val offenders = generic.flatMap { f ->
            Regex("\"([^\"\\\\]*)\"").findAll(f.readText()).map { it.groupValues[1] }.filter { it in ids }.map { "${f.name}: \"$it\"" }.toList()
        }
        assertTrue("Configuration ids in generic code: $offenders", offenders.isEmpty())
    }

    /**
     * Configuration as a service: Android UI and IME code reach configuration only through ConfigurationService.
     * Only the app's data layer may construct the implementation.
     */
    @Test fun appCodeUsesOnlyTheConfigurationService() {
        val app = File("../app/src/main/java/dev/mollikey/app")
        assertTrue("app sources found", app.isDirectory)
        val forbidden = listOf("dev.mollikey.core.activation.", "dev.mollikey.core.model.Codec", "dev.mollikey.core.compile.Compiler",
            "dev.mollikey.core.validation.Validator", "dev.mollikey.core.edit.Editing", "dev.mollikey.core.templates.",
            "dev.mollikey.core.config.LocalConfigurationService")
        val offenders = app.walkTopDown().filter { it.isFile && it.extension == "kt" && it.parentFile.name != "data" }.flatMap { f ->
            val text = f.readText()
            forbidden.filter { fq ->
                val pkg = fq.substringBeforeLast('.'); val simple = fq.substringAfterLast('.')
                // Direct import or fully qualified use, or a wildcard import of the package plus use of the simple name.
                text.contains(fq) || (simple.isNotEmpty() && text.contains("import $pkg.*") && Regex("\\b$simple\\b").containsMatchIn(text))
            }.map { "${f.name}: $it" }
        }.toList()
        assertTrue("Bypasses the configuration service: $offenders", offenders.isEmpty())
    }

    /**
     * Every authoring change goes through `Authoring.perform` (named for undo, undo buttons refreshed, the keyboard
     * updated). Found on the phone (15 October): Library › Pictures & sounds set the draft itself, so its changes
     * couldn't be undone and never reached the keyboard. Only Authoring.kt may set the draft; the one exception is
     * starting a fresh draft when the stored one can't be read (DraftProblems), where there is nothing to undo.
     */
    /**
     * D55 (UX review, 24 October): every way of opening a pack shows it first; only the offer's Install installs. In the
     * app's screens `installPack(` may be called only by the offer dialog (MainActivity) and defined in WordsAndPacks.
     */
    @Test fun everyPackRouteShowsTheOfferBeforeInstalling() {
        val ui = File("../app/src/main/java/dev/mollikey/app/ui")
        val calls = ui.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            f.readLines().withIndex().filter { (_, l) -> "installPack(a, " in l && "fun installPack" !in l }.map { (i, l) -> "${f.name}:${i + 1}" to l }
        }.toList()
        assertEquals("only the offer dialog installs: ${calls.map { it.first }}", 1, calls.size)
        assertTrue("…and it is the offer's Install button", calls.single().second.contains("packOffer = null") && calls.single().first.startsWith("MainActivity.kt"))
    }

    @Test fun screensChangeTheDraftOnlyThroughTheAuthoringPath() {
        val ui = File("../app/src/main/java/dev/mollikey/app/ui")
        assertTrue("ui sources found", ui.isDirectory)
        val offenders = ui.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "Authoring.kt" }.flatMap { f ->
            f.readLines().withIndex().filter { (_, l) -> Regex("""\.draft\s*=[^=]""").containsMatchIn(l) && "DraftProblems(" !in l }
                .map { (i, _) -> "${f.name}:${i + 1}" }
        }.toList()
        assertTrue("Sets the draft outside Authoring.perform: $offenders", offenders.isEmpty())
    }

    /**
     * ClipboardPolicy (D33, narrowed by the owner in D50): copy, cut and paste are host editor commands. The one
     * exception is RecentClips, which reads recent copies only to show them in the bar: no other production code may
     * read, write or observe the system clipboard, and RecentClips itself may not log, write files or use stored
     * preferences (what was copied is never kept or sent). Enforced here rather than promised in documentation.
     */
    @Test fun productionCodeNeverTouchesTheClipboard() {
        val roots = listOf(File("../app/src/main"), File("src/main"))
        assertTrue("sources found", roots.all { it.isDirectory })
        val clipboardApis = listOf("ClipboardManager", "CLIPBOARD_SERVICE", "PrimaryClip", "primaryClip",
            "LocalClipboard", "OnPrimaryClipChangedListener", "ClipData", "android.content.Clipboard")
        val recentClips = File("../app/src/main/java/dev/mollikey/app/ime/RecentClips.kt")
        assertTrue("the one sanctioned reader exists", recentClips.isFile)
        val keeps = listOf("Log.", "println", "FileOutputStream", "openFileOutput", "writeText", "writeBytes", "SharedPreferences", "getSharedPreferences", "Repository")
            .filter { it in recentClips.readText() }
        assertTrue("RecentClips must keep nothing: $keeps", keeps.isEmpty())
        val commentPattern = Regex("""/\*.*?\*/|//.*$""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.MULTILINE))
        val offenders = roots.flatMap { root ->
            root.walkTopDown().filter { it.isFile && it.canonicalPath != recentClips.canonicalPath && (it.extension == "kt" || it.extension == "java" || it.extension == "xml") }.flatMap { f ->
                val codeOnly = f.readText().replace(commentPattern, " ")
                clipboardApis.filter { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(codeOnly) }.map { "${f.name}: $it" }
            }
        }
        assertTrue("Clipboard access in production code: $offenders", offenders.isEmpty())
        val netApis = listOf("HttpURLConnection", "HttpsURLConnection", "java.net.Socket", "java.net.URL", "OkHttp", "Retrofit")
        val netOffenders = roots.flatMap { root ->
            root.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.flatMap { f ->
                val codeOnly = f.readText().replace(commentPattern, " ")
                netApis.filter { it in codeOnly }.map { "${f.name}: $it" }
            }
        }
        assertTrue("Offline-only rule (D58) network APIs in production code: $netOffenders", netOffenders.isEmpty())
    }

    @Test fun coreHasNoAndroidDependency() {
        val src = File("src/main/kotlin")
        val bad = src.walkTopDown().filter { it.isFile && it.readText().contains("import android.") }.toList()
        assertTrue(bad.toString(), bad.isEmpty())
    }
}
