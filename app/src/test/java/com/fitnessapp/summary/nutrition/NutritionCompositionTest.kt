package com.fitnessapp.summary.nutrition

import org.junit.Assert.*
import org.junit.Test

class NutritionCompositionTest {
    private fun reference(vararg nutrients: NutrientValue, unit: String = "g", basis: Double = 100.0) = FoodReference(
        "source:version:fixture", "Reference fixture", "catalog", "version-fixture", "https://example.invalid/food", "fixture",
        basisQuantity = basis, basisUnit = unit, nutrients = nutrients.toList())
    private fun nutrient(id: String, amount: Double?, unit: String = "g", source: String = "catalog") =
        NutrientValue(id, id, unit, amount, source, "version-fixture", "https://example.invalid/nutrient")

    @Test fun fillsMissingValuesOnTheOriginalBasisWhileKeepingKnownLabelZero() {
        val zero = nutrient("protein_g", 0.0, source = "label")
        val known = nutrient("energy_kcal", 120.0, "kcal", "label")
        val unknown = nutrient("fiber_g", null, source = "label")
        val original = NutritionItem(name = "Label fixture", quantity = 150.0, basisQuantity = 200.0,
            nutrients = listOf(zero, known, unknown), notes = "Original label", foodId = "original-label-identity")
        val result = NutritionComposition.completeFromReference(original, reference(
            nutrient("protein_g", 10.0), nutrient("energy_kcal", 200.0, "kcal"),
            nutrient("fiber_g", 3.0), nutrient("vitamin_c_mg", 2.0, "mg")))
        assertEquals(zero, result.nutrients.first { it.id == "protein_g" })
        assertEquals(known, result.nutrients.first { it.id == "energy_kcal" })
        assertEquals(6.0, result.nutrients.first { it.id == "fiber_g" }.amount!!, 0.0)
        assertEquals(4.0, result.nutrients.first { it.id == "vitamin_c_mg" }.amount!!, 0.0)
        assertEquals(original.id, result.id)
        assertEquals(original.foodId, result.foodId)
        assertEquals(original.quantity, result.quantity, 0.0)
        assertFalse(result.estimated)
        assertTrue(result.notes.startsWith("Original label\n"))
        assertEquals(4.5, NutritionAnalytics.totals(listOf(result)).first { it.id == "fiber_g" }.amount!!, 0.0)
    }

    @Test fun onlyAdditionsBecomeEstimatedAndKeepTheirSourceVersionAndUrl() {
        val value = nutrient("selenium_ug", 7.0, "ug", "specific-dataset")
        val result = NutritionComposition.completeFromReference(NutritionItem(name = "Fixture"), reference(value))
        val addition = result.nutrients.single()
        assertTrue(addition.estimated)
        assertEquals(value.source, addition.source)
        assertEquals(value.sourceVersion, addition.sourceVersion)
        assertEquals(value.sourceUrl, addition.sourceUrl)
    }

    @Test fun missingSourceAmountsRemainUnknownAndCannotTurnIntoZero() {
        val missing = nutrient("fiber_g", null, source = "label")
        val original = NutritionItem(name = "Fixture", nutrients = listOf(missing))
        assertEquals(original, NutritionComposition.completeFromReference(original,
            reference(nutrient("fiber_g", null), nutrient("vitamin_c_mg", null, "mg"))))
    }

    @Test fun unitsPortionsAndSupplementsRequireAnExplicitKnownBasis() {
        val original = NutritionItem(name = "Fixture")
        assertThrows(IllegalArgumentException::class.java) {
            NutritionComposition.completeFromReference(original, reference(unit = "ml"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            NutritionComposition.completeFromReference(original.copy(basisUnit = "unit"), reference(unit = "unit"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            NutritionComposition.completeFromReference(original.copy(sourceType = "supplement"), reference())
        }
        assertThrows(IllegalArgumentException::class.java) {
            NutritionComposition.completeFromReference(original.copy(nutrients = listOf(nutrient("iodine", null, "mg"))),
                reference(nutrient("iodine", 5.0, "ug")))
        }
    }

    @Test fun completionCannotTruncateExistingNotesToFitItsExplanation() {
        val original = NutritionItem(name = "Fixture", notes = "x".repeat(6000))
        assertThrows(IllegalArgumentException::class.java) {
            NutritionComposition.completeFromReference(original, reference(nutrient("fiber_g", 1.0)))
        }
        assertEquals(6000, original.notes.length)
    }

    @Test fun scalingFoodKeepsSupplementsSourcesAndEstimateFlagsUnchanged() {
        val food = NutritionItem(name = "Food fixture", quantity = 200.0, estimated = true,
            foodId = "source-fixture", nutrients = listOf(nutrient("fiber_g", 2.0)), notes = "Original note")
        val supplement = NutritionItem(name = "Supplement fixture", sourceType = "supplement", quantity = 2.0,
            basisQuantity = 1.0, basisUnit = "unit")
        val result = NutritionComposition.scaleFoodPortion(listOf(food, supplement), 25.0)
        assertEquals(50.0, result.first().quantity, 0.0)
        assertEquals(food.id, result.first().id)
        assertEquals(food.foodId, result.first().foodId)
        assertEquals(food.nutrients, result.first().nutrients)
        assertTrue(result.first().estimated)
        assertTrue(result.first().notes.contains("25%"))
        assertTrue(result.first().notes.contains("200 g"))
        assertEquals(supplement, result.last())
    }

    @Test fun scalingRefusesUnknownFoodQuantityOrInvalidPercentWithoutChangingTheDraft() {
        val unknown = NutritionItem(name = "Unknown quantity fixture", quantity = 0.0)
        assertThrows(IllegalArgumentException::class.java) { NutritionComposition.scaleFoodPortion(listOf(unknown), 50.0) }
        val known = unknown.copy(quantity = 100.0)
        for (percent in listOf(0.0, -1.0, 100.1, Double.NaN)) {
            assertThrows(IllegalArgumentException::class.java) { NutritionComposition.scaleFoodPortion(listOf(known), percent) }
        }
        assertEquals(0.0, unknown.quantity, 0.0)
        assertEquals(100.0, known.quantity, 0.0)
    }
}
