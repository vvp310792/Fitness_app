package com.fitnessapp.summary

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fitnessapp.summary.nutrition.NutrientValue
import com.fitnessapp.summary.nutrition.NutritionItem
import com.fitnessapp.summary.nutrition.NutritionRecipe
import com.fitnessapp.summary.nutrition.NutritionRepository
import com.fitnessapp.summary.nutrition.NutritionRetention
import com.fitnessapp.summary.ui.nutrition.NutritionRecipeEditor
import com.fitnessapp.summary.ui.theme.FitnessSummaryTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Synthetic editor fixtures on an isolated CI emulator, never a real diary or model benchmark. */
@RunWith(AndroidJUnit4::class)
class NutritionRecipeEditorRegressionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun openIngredientDraftCannotBorrowAConcurrentRecipeRevision() {
        val app = ApplicationProvider.getApplicationContext<FitnessSummaryApp>()
        val repo = app.nutritionRepository
        prepare(repo)
        val ingredient = NutritionItem(name = "TEST_ONLY_INGREDIENT", quantity = 100.0, notes = "fixture-v1")
        val first = runBlocking {
            repo.saveRecipe(NutritionRecipe(name = "TEST_ONLY_RECIPE_CAS_${UUID.randomUUID()}",
                items = listOf(ingredient), localOwnerId = repo.owner.value))
        }
        var probe: EditorProbe? = null
        try {
            val editor = showEditor(app, first).also { probe = it }
            compose.onNodeWithTag("nutrition-recipe-editor").performScrollToNode(hasText("Количество и состав"))
            compose.onNodeWithText("Количество и состав").performClick()
            compose.onNodeWithText("Количество на весь рецепт").performTextReplacement("110")

            // The parent is still clean while its child owns this V1 draft. A real
            // Room update must reach the composition before the child is applied.
            val latest = runBlocking {
                repo.saveRecipe(first.copy(items = listOf(ingredient.copy(quantity = 200.0, notes = "fixture-remote-v2"))))
            }
            compose.waitUntil(15000) { editor.composedVersion.get() == latest.localVersion }
            compose.waitForIdle()
            compose.onNodeWithText("Количество на весь рецепт").assert(hasText("110"))
            compose.onNodeWithText("Сохранить продукт").performScrollTo().performClick()
            compose.onNodeWithTag("nutrition-recipe-editor").performScrollToNode(hasText("Сохранить рецепт"))
            compose.onNodeWithText("Сохранить рецепт").performClick()

            compose.waitUntil(15000) {
                compose.onAllNodesWithText("Запись обновилась в фоне.", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals("A stale save must leave the editor open", 0, editor.closes.get())
            assertEquals("The latest persisted ingredient and its untouched notes must survive", latest,
                runBlocking { repo.getRecipe(first.id) })

            // The rejected local edit remains available for an explicit resolution.
            compose.onNodeWithTag("nutrition-recipe-editor").performScrollToNode(hasText("Количество и состав"))
            compose.onNodeWithText("Количество и состав").performClick()
            compose.onNodeWithText("Количество на весь рецепт").assert(hasText("110"))
        } finally {
            probe?.let { editor -> compose.runOnIdle { editor.visible.value = false } }
            runBlocking { repo.deleteRecipe(first.id) }
        }
    }

    @Test fun openingAndApplyingProcessingFieldsPreservesTheirExactValues() {
        val app = ApplicationProvider.getApplicationContext<FitnessSummaryApp>()
        val repo = app.nutritionRepository
        prepare(repo)
        val ingredient = NutritionItem(name = "TEST_ONLY_PRECISION_INGREDIENT", quantity = 1000.0,
            nutrients = listOf(NutrientValue("energy_kcal", "Energy fixture", "kcal", 100.0, "fixture", "version-1")))
        val first = runBlocking {
            repo.saveRecipe(NutritionRecipe(name = "TEST_ONLY_RECIPE_PRECISION_${UUID.randomUUID()}",
                items = listOf(ingredient), yieldGrams = 400.125,
                edibleFractions = mapOf(ingredient.id to 0.81234567),
                retentionFactors = listOf(NutritionRetention(ingredient.id, "energy_kcal", 0.54321098, "Explicit precision fixture")),
                localOwnerId = repo.owner.value))
        }
        var probe: EditorProbe? = null
        try {
            val editor = showEditor(app, first).also { probe = it }
            val renamed = first.name + "_EDITED"
            compose.onNodeWithText("Название рецепта").performTextReplacement(renamed)

            // Applying an unchanged field is not consent to round its stored value.
            compose.onNodeWithTag("nutrition-recipe-editor").performScrollToNode(hasText("В блюдо вошло:", substring = true))
            compose.onNodeWithText("В блюдо вошло:", substring = true).performClick()
            compose.onNodeWithText("Применить").performClick()
            compose.onNodeWithTag("nutrition-recipe-editor").performScrollToNode(hasText("Сохранность нутриентов"))
            compose.onNodeWithText("Сохранность нутриентов").performClick()
            compose.onNodeWithText("Применить").performClick()
            compose.onNodeWithTag("nutrition-recipe-editor").performScrollToNode(hasText("Сохранить рецепт"))
            compose.onNodeWithText("Сохранить рецепт").performClick()
            compose.waitUntil(15000) { editor.closes.get() == 1 }

            val saved = requireNotNull(runBlocking { repo.getRecipe(first.id) })
            assertEquals(renamed, saved.name)
            assertEquals(first.localVersion + 1, saved.localVersion)
            assertEquals("An untouched measured yield must not be display-rounded", first.yieldGrams!!, saved.yieldGrams!!, 0.0)
            assertEquals(first.edibleFractions, saved.edibleFractions)
            assertEquals(first.retentionFactors, saved.retentionFactors)
            assertEquals(first.items, saved.items)
        } finally {
            probe?.let { editor -> compose.runOnIdle { editor.visible.value = false } }
            runBlocking { repo.deleteRecipe(first.id) }
        }
    }

    private fun prepare(repo: NutritionRepository) {
        check(repo.owner.value == NutritionRepository.LOCAL_OWNER) { "This test requires an unsigned-in CI emulator" }
        runBlocking { repo.setServerUrl("") }
    }

    private class EditorProbe {
        val visible = mutableStateOf(true)
        val composedVersion = AtomicLong(-1)
        val closes = AtomicInteger(0)
    }

    private fun showEditor(app: FitnessSummaryApp, first: NutritionRecipe): EditorProbe {
        val probe = EditorProbe()
        val repo = app.nutritionRepository
        val owner = requireNotNull(first.localOwnerId)
        compose.setContent {
            val recipes by remember(repo) { repo.observeRecipes() }.collectAsState(initial = listOf(first))
            val current = recipes.firstOrNull { it.id == first.id } ?: first
            // Observe the actual composition, rather than relying on a timed sleep
            // or only checking a database value that the UI has not received yet.
            SideEffect { probe.composedVersion.set(current.localVersion) }
            FitnessSummaryTheme {
                if (probe.visible.value) NutritionRecipeEditor(app, owner, current, onClose = {
                    probe.visible.value = false
                    probe.closes.incrementAndGet()
                })
            }
        }
        compose.waitForIdle()
        return probe
    }
}
