package dev.mollikey.app

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.mollikey.app.data.Repository
import dev.mollikey.app.ime.KeyboardView
import dev.mollikey.app.ui.MainActivity
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SliceB3HardeningTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun groupScreenRowSelectAndResetKeyColourArePlacementOnly() {
        val repo = Repository.get(compose.activity.applicationContext)
        val builtInGroupIds = repo.config.builtInObjects().filter { it.kind == dev.mollikey.core.model.Kind.GROUP }.map { it.id }.toSet()
        val readOnlyGroupIds = repo.config.readOnlyObjects().filter { it.kind == dev.mollikey.core.model.Kind.GROUP }.map { it.id }.toSet()
        val popups = repo.config.popupOnlyGroups()
        val ws = repo.config.draft().workspace!!
        val targetGroup = ws.groups.firstOrNull { g ->
            g.id !in readOnlyGroupIds && (g.id !in popups || g.id !in builtInGroupIds) && g.placements.size >= 2 && g.placements.filter { it.row == g.placements.first().row }.all { it.background == null }
        } ?: ws.groups.first { g ->
            g.id !in readOnlyGroupIds && (g.id !in popups || g.id !in builtInGroupIds) && g.placements.isNotEmpty()
        }
        val groupLabel = targetGroup.name?.takeIf { it.isNotBlank() }
            ?: targetGroup.id.replace('-', ' ').replace('_', ' ').replaceFirstChar { it.uppercase() }
        val targetRow = targetGroup.placements.minOf { it.row }

        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Library")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Library").performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Groups")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Groups").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasText(groupLabel) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() ||
                compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Built-in examples", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        if (compose.onAllNodes(hasText(groupLabel) and hasClickAction()).fetchSemanticsNodes().isEmpty()) {
            compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Built-in examples", substring = true))
                .onFirst().performScrollTo().performClick()
        }
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(groupLabel) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasText(groupLabel) and hasClickAction()).onFirst().performScrollTo().performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription("Group options"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasContentDescription("Group options"), useUnmergedTree = true).performClick()
        compose.onNodeWithText("Select keys").performClick()

        // Initially no keys selected: Reset key colour is disabled, Row select is enabled
        compose.onNodeWithText("Row select").assertIsEnabled()

        // Selecting a row selects keys in the first row and enables colour editing
        compose.onNodeWithText("Row select").performClick()
        compose.onNodeWithText("Change key colour").assertIsEnabled().performClick()
        compose.onNode(hasContentDescription("Key colour: Blue"), useUnmergedTree = true).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription("Group options"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

        val afterSet = repo.config.draft().workspace!!.groups.first { it.id == targetGroup.id }
        assertTrue(
            "Row colour override must apply to placements",
            afterSet.placements.any { it.row == targetRow && it.background != null },
        )

        // Re-enter Select keys, pick Row select, and reset key colour back to null
        compose.onNode(hasContentDescription("Group options"), useUnmergedTree = true).performClick()
        compose.onNodeWithText("Select keys").performClick()
        compose.onNodeWithText("Reset key colour").assertIsNotEnabled()
        compose.onNodeWithText("Row select").performClick()
        compose.onNodeWithText("Reset key colour").assertIsEnabled().performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription("Group options"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

        val afterReset = repo.config.draft().workspace!!.groups.first { it.id == targetGroup.id }
        assertTrue(
            "Reset key colour must clear row placement backgrounds",
            afterReset.placements.filter { it.row == targetRow }.all { it.background == null },
        )
    }

    @Test
    fun previewEditModeAndNullableRepoGuardsDoNotCrash() {
        compose.activityRule.scenario.onActivity { activity ->
            val view = KeyboardView(activity, repo = null)
            view.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(400, android.view.View.MeasureSpec.AT_MOST),
            )
            view.layout(0, 0, 1080, view.measuredHeight)
        }
        assertTrue(VariantBridge.ACTIVE)
    }
}
