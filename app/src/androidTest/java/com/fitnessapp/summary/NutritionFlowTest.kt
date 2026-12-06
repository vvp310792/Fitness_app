package com.fitnessapp.summary

import android.graphics.Bitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.fitnessapp.summary.nutrition.NutritionAnalytics
import com.fitnessapp.summary.nutrition.NutritionRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate

/** UI-only arithmetic fixture on an isolated CI emulator, never a real diary or model benchmark. */
@RunWith(AndroidJUnit4::class)
class NutritionFlowTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun measuredRecipeUsesEdibleFractionRetentionAndCookedPortion() {
        val app = ApplicationProvider.getApplicationContext<FitnessSummaryApp>()
        val repo = app.nutritionRepository
        check(repo.owner.value == NutritionRepository.LOCAL_OWNER) { "This test requires an unsigned-in emulator" }
        runBlocking { repo.setServerUrl("") }
        val title = "TEST_ONLY_RECIPE_FLOW"
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                compose.onNode(hasText("Еда") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
                compose.onNodeWithText("Мои блюда").performScrollTo().performClick()
                compose.onNodeWithTag("nutrition-list").performScrollToNode(hasText("Создать рецепт"))
                compose.onNodeWithText("Создать рецепт").performClick()
                compose.onNodeWithText("Название рецепта").performTextReplacement(title)
                activity.recreate()
                compose.waitForIdle()
                compose.onNodeWithText("Измеренный выход готового блюда, г").performTextReplacement("400")
                compose.onNodeWithTag("nutrition-recipe-editor").performScrollToNode(hasText("Ввести состав"))
                compose.onNodeWithText("Ввести состав").performClick()
                compose.onNodeWithText("Название продукта или БАД").performTextReplacement("TEST_ONLY_RECIPE_INGREDIENT")
                compose.onNodeWithText("Количество на весь рецепт").performTextReplacement("1000")
                compose.onNodeWithText("На указанную основу, ккал").performScrollTo().performTextReplacement("100")
                compose.onNodeWithText("Применить значение").performScrollTo().performClick()
                compose.onNodeWithText("Сохранить продукт").performScrollTo().performClick()
                compose.onNodeWithTag("nutrition-recipe-editor").performScrollToNode(hasText("В блюдо вошло:", substring = true))
                compose.onNodeWithText("В блюдо вошло:", substring = true).performClick()
                compose.onNodeWithText("Съедобная доля, %").performTextReplacement("80")
                compose.onNodeWithText("Применить").performClick()
                compose.onNodeWithTag("nutrition-recipe-editor").performScrollToNode(hasText("Сохранность нутриентов"))
                compose.onNodeWithText("Сохранность нутриентов").performClick()
                compose.onNodeWithText("Сохранилось, %").performTextReplacement("50")
                compose.onNodeWithTag("nutrition-retention-dialog").performScrollToNode(hasText("Источник коэффициента и способ готовки"))
                compose.onNodeWithText("Источник коэффициента и способ готовки").performTextReplacement("TEST_ONLY arithmetic fixture")
                compose.onNodeWithText("Применить").performClick()
                compose.onNodeWithTag("nutrition-recipe-editor").performScrollToNode(hasText("Сохранить рецепт"))
                compose.onNodeWithText("Сохранить рецепт").performClick()
                compose.waitUntil(15000) { runBlocking { repo.observeRecipes().first().any { it.name == title } } }
                val recipe = runBlocking { repo.observeRecipes().first().single { it.name == title } }
                assertTrue(recipe.isTemplate)
                assertEquals(400.0, recipe.yieldGrams!!, 0.0)
                val tag = "nutrition-recipe:" + recipe.id
                compose.onNodeWithTag("nutrition-list").performScrollToNode(hasTestTag(tag))
                compose.onNode(hasText("Записать порцию") and hasAnyAncestor(hasTestTag(tag))).performClick()
                compose.onNodeWithText("Съедено готового блюда, г").performTextReplacement("200")
                compose.onNodeWithText("Создать черновик порции").performClick()
                compose.waitUntil(15000) { runBlocking { repo.observeMeals().first().any { it.title == title } } }
                val draft = runBlocking { repo.observeMeals().first().single { it.title == title } }
                assertEquals("draft", draft.status)
                assertEquals(400.0, draft.items.single().quantity, 0.0)
                assertEquals(200.0, NutritionAnalytics.totals(draft.items).first { it.id == "energy_kcal" }.amount!!, 0.0)
                assertTrue(draft.items.single().nutrients.all { it.estimated })
                compose.onNodeWithTag("nutrition-meal-editor").performScrollToNode(hasText("Подтвердить состав и сохранить"))
                screenshot("measured_recipe_portion")
                compose.onNodeWithText("Подтвердить состав и сохранить").performClick()
                compose.waitUntil(15000) { runBlocking { repo.getMeal(draft.id)?.status == "confirmed" } }
                val stillTemplate = runBlocking { repo.observeRecipes().first().single { it.id == recipe.id } }
                assertEquals(1000.0, stillTemplate.items.single().quantity, 0.0)
                assertEquals(400.0, stillTemplate.yieldGrams!!, 0.0)
                assertEquals(1, runBlocking { repo.observeRecipes().first().count { it.name == title } })
            }
        } finally {
            runBlocking {
                repo.observeMeals().first().filter { it.title == title }.forEach { repo.deleteMeal(it.id) }
                repo.observeRecipes().first().filter { it.name == title }.forEach { repo.deleteRecipe(it.id) }
            }
        }
    }

    @Test fun manualFoodSurvivesRotationAndQuickCorrection() {
        val app = ApplicationProvider.getApplicationContext<FitnessSummaryApp>()
        val repo = app.nutritionRepository
        check(repo.owner.value == NutritionRepository.LOCAL_OWNER) { "This test requires an unsigned-in emulator" }
        runBlocking { repo.setServerUrl("") }
        val title = "TEST_ONLY_NUTRITION_FLOW"
        var created: String? = null
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                compose.onNode(hasText("Еда") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
                compose.onNodeWithTag("nutrition-list").performScrollToNode(hasText("Записать еду или БАД"))
                compose.onNodeWithText("Записать еду или БАД").performClick()
                compose.waitUntil(15000) { compose.onAllNodesWithText("Название").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Название").performTextReplacement(title)
                // A partially typed date must remain editable, including across recreation.
                compose.onNodeWithText("Дата ГГГГ-ММ-ДД").performTextReplacement("")
                activity.recreate()
                compose.waitForIdle()
                compose.onNodeWithText("Дата ГГГГ-ММ-ДД").performTextReplacement(LocalDate.now().toString())
                compose.onNodeWithTag("nutrition-meal-editor").performScrollToNode(hasText("Вручную / БАД"))
                compose.onNodeWithText("Вручную / БАД").performClick()
                compose.onNodeWithText("Название продукта или БАД").performTextReplacement("TEST_ONLY_FOOD")
                compose.onNodeWithText("Съеденное количество").performTextReplacement("150")
                compose.onNodeWithText("На указанную основу, ккал").performScrollTo().performTextReplacement("200")
                compose.onNodeWithText("Применить значение").performScrollTo().performClick()
                compose.onNodeWithText("Сохранить продукт").performScrollTo().performClick()
                compose.onNodeWithTag("nutrition-meal-editor").performScrollToNode(hasText("Подтвердить состав и сохранить"))
                compose.onNodeWithText("Подтвердить состав и сохранить").performClick()
                compose.waitUntil(15000) { runBlocking { repo.observeMeals().first().any { it.title == title && it.status == "confirmed" } } }
                var saved = runBlocking { repo.observeMeals().first().single { it.title == title } }
                created = saved.id
                assertEquals(300.0, NutritionAnalytics.totals(saved.items).first { it.id == "energy_kcal" }.amount!!, 0.0)
                compose.onNodeWithTag("nutrition-list").performScrollToNode(hasText(title))
                compose.onNodeWithText(title).performClick()
                compose.onNodeWithTag("nutrition-meal-editor").performScrollToNode(hasText("150 г · изменить"))
                compose.onNodeWithText("150 г · изменить").performClick()
                compose.onNodeWithText("Съедено, г").performTextReplacement("300")
                compose.onNodeWithText("Применить").performClick()
                compose.onNodeWithTag("nutrition-meal-editor").performScrollToNode(hasText("Подтвердить состав и сохранить"))
                compose.onNodeWithText("Подтвердить состав и сохранить").performClick()
                compose.waitUntil(15000) { runBlocking { repo.getMeal(created!!)?.items?.singleOrNull()?.quantity == 300.0 } }
                saved = runBlocking { repo.getMeal(created!!)!! }
                assertEquals(600.0, NutritionAnalytics.totals(saved.items).first { it.id == "energy_kcal" }.amount!!, 0.0)
                assertEquals(1, runBlocking { repo.observeMeals().first().count { it.title == title } })
                screenshot("diary")
                compose.onNodeWithTag("nutrition-list").performScrollToIndex(0)
                compose.onNodeWithText("Динамика").performClick()
                screenshot("trends_empty_coverage")
            }
        } finally {
            runBlocking {
                repo.observeMeals().first().filter { it.title == title }.forEach { repo.deleteMeal(it.id) }
                repo.observeRecipes().first().filter { it.name == title }.forEach { repo.deleteRecipe(it.id) }
            }
        }
    }
    @Test fun quickTextFromFirstScreenIsSavedWithoutNavigation() {
        val app = ApplicationProvider.getApplicationContext<FitnessSummaryApp>()
        val repo = app.nutritionRepository
        check(repo.owner.value == NutritionRepository.LOCAL_OWNER)
        runBlocking { repo.setServerUrl("") }
        val marker = "TEST_ONLY_QUICK_FOOD 150 г"
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                compose.onNodeWithTag("quick-food-camera").assertIsDisplayed()
                compose.onNodeWithTag("quick-food-text").assertIsDisplayed().performClick()
                compose.onNodeWithTag("quick-food-input").performTextInput(marker)
                activity.recreate()
                compose.waitForIdle()
                compose.onNodeWithText("Сохранить и распознать").performClick()
                compose.waitUntil(15000) {
                    runBlocking { repo.observeMeals().first().any { it.text == marker && it.recognitionState == "queued" } }
                }
                val meal = runBlocking { repo.observeMeals().first().single { it.text == marker } }
                assertEquals("draft", meal.status)
                assertEquals(LocalDate.now().toString(), meal.date)
                compose.waitUntil(15000) { compose.onAllNodesWithTag("quick-food-open").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("quick-food-camera").assertIsDisplayed()
                screenshot("quick_food_home")
                compose.onNodeWithTag("quick-food-open").performClick()
                compose.onNodeWithTag("nutrition-meal-editor").assertIsDisplayed()
            }
        } finally {
            runBlocking { repo.observeMeals().first().filter { it.text == marker }.forEach { repo.deleteMeal(it.id) } }
        }
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "nutrition-flow").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
