package com.fitnessapp.summary.nutrition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NutritionRecognitionHintsTest {
    @Test fun rememberedDishHintsContainNamesButNeverOldAmounts() {
        val recipe = NutritionRecipe(id = "recipe", name = "Каша овсяная", items = listOf(
            NutritionItem(name = "Овсяные хлопья", quantity = 70.0,
                nutrients = listOf(NutrientValue("energy_kcal", "Энергия", "kcal", 370.0)))
        ))
        val hint = NutritionRecognitionHints.forRequest("овсяная каша", listOf(recipe))
            .getJSONArray("knownDishes").getJSONObject(0)
        assertEquals("Каша овсяная", hint.getString("name"))
        assertEquals("Овсяные хлопья", hint.getJSONArray("ingredients").getString(0))
        assertFalse(hint.toString().contains("quantity"))
        assertFalse(hint.toString().contains("nutrients"))
        assertFalse(hint.toString().contains("370"))
    }

    @Test fun unrelatedNamesDoNotBecomeRememberedCandidates() {
        val recipe = NutritionRecipe(name = "Рыба запечённая", items = emptyList())
        assertEquals(emptyList<NutritionRecipe>(), NutritionRecognitionHints.matching("Овсяная каша", listOf(recipe)))
    }

    @Test fun multibyteNamesStayBelowServerFortyKiBBudget() {
        val recipes = (1..30).map { index -> NutritionRecipe(id = "recipe-$index", name = "Я".repeat(150),
            items = (1..8).map { NutritionItem(name = "Ж".repeat(100)) }) }
        val hints = NutritionRecognitionHints.forRequest("", recipes)
        assertTrue(hints.toString().toByteArray(Charsets.UTF_8).size <= 40 * 1024)
        assertTrue(hints.getJSONArray("knownDishes").length() > 0)
    }
}
