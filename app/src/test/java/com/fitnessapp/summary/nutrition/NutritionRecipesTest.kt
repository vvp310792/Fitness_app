package com.fitnessapp.summary.nutrition

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Arithmetic and protocol fixtures; these values are not food measurements or retention recommendations. */
class NutritionRecipesTest {
    private val ingredient = NutritionItem(name = "Arithmetic fixture", quantity = 1000.0, notes = "Original ingredient note",
        nutrients = listOf(
            NutrientValue("energy_kcal", "Energy fixture", "kcal", 100.0, "fixture", "version-1", "https://example.invalid/fixture"),
            NutrientValue("fiber_g", "Zero fixture", "g", 0.0, "fixture", "version-1"),
            NutrientValue("vitamin_b12_ug", "Unknown fixture", "ug", null, "fixture", "version-1")
        ))
    private val recipe = NutritionRecipe(name = "Measured-yield fixture", items = listOf(ingredient), yieldGrams = 400.0,
        edibleFractions = mapOf(ingredient.id to 0.8), retentionFactors = listOf(
            NutritionRetention(ingredient.id, "energy_kcal", 0.5, "Explicit arithmetic fixture"),
            NutritionRetention(ingredient.id, "vitamin_b12_ug", 0.0, "Unknown-value boundary fixture")
        ), isTemplate = true)

    @Test fun measuredYieldEdibleFractionAndRetentionComposeWithoutChangingTheOriginal() {
        val portion = NutritionRecipes.itemsForPortion(recipe, 200.0).single()
        assertEquals(400.0, portion.quantity, 0.0)
        assertEquals(50.0, portion.nutrients.first { it.id == "energy_kcal" }.amount!!, 0.0)
        assertEquals(200.0, NutritionAnalytics.totals(listOf(portion)).first { it.id == "energy_kcal" }.amount!!, 0.0)
        assertEquals(1000.0, recipe.items.single().quantity, 0.0)
        assertEquals(100.0, recipe.items.single().nutrients.first().amount!!, 0.0)
        assertEquals(ingredient.notes, recipe.items.single().notes)
        assertTrue(portion.notes.contains("готовый выход 400 г"))
        assertTrue(portion.notes.contains("съедено 200 г"))
        assertTrue(portion.notes.contains("Съедобная доля ингредиента: 0.8"))
        assertTrue(portion.notes.contains("Explicit arithmetic fixture"))
    }

    @Test fun zeroAndUnknownRemainDistinctEvenWithZeroRetention() {
        val portion = NutritionRecipes.itemsForPortion(recipe, 200.0).single()
        assertEquals(0.0, portion.nutrients.first { it.id == "fiber_g" }.amount!!, 0.0)
        assertNull(portion.nutrients.first { it.id == "vitamin_b12_ug" }.amount)
        assertTrue(portion.estimated)
        assertTrue(portion.nutrients.all { it.estimated })
        val energy = portion.nutrients.first { it.id == "energy_kcal" }
        assertEquals(ingredient.nutrients.first().source, energy.source)
        assertEquals(ingredient.nutrients.first().sourceVersion, energy.sourceVersion)
        assertEquals(ingredient.nutrients.first().sourceUrl, energy.sourceUrl)
        assertTrue(portion.notes.contains("коэффициенты сохранности не заданы"))
        assertTrue(portion.notes.contains("остаётся неизвестным"))
    }

    @Test fun mixedIngredientUnitsAreScaledAsFractionsWithoutDensityConversion() {
        val items = listOf(NutritionItem(name = "Gram fixture", quantity = 100.0),
            NutritionItem(name = "Volume fixture", quantity = 250.0, basisUnit = "ml"),
            NutritionItem(name = "Unit fixture", quantity = 2.0, basisQuantity = 1.0, basisUnit = "unit"))
        val result = NutritionRecipes.itemsForPortion(NutritionRecipe(name = "Units fixture", items = items, yieldGrams = 1000.0), 250.0)
        assertEquals(listOf("g", "ml", "unit"), result.map { it.basisUnit })
        assertEquals(listOf(25.0, 62.5, 0.5), result.map { it.quantity })
        assertEquals(items.map { it.basisQuantity }, result.map { it.basisQuantity })
        assertEquals(items.map { it.id }, result.map { it.id })
    }

    @Test fun invalidPortionAndProcessingReferencesAreRejectedBeforeCalculation() {
        for (portion in listOf(0.0, -1.0, 401.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { NutritionRecipes.itemsForPortion(recipe, portion) }
        }
        val invalid = listOf(
            recipe.copy(yieldGrams = null),
            recipe.copy(yieldGrams = 0.0),
            recipe.copy(items = listOf(ingredient.copy(sourceType = "supplement"))),
            recipe.copy(edibleFractions = mapOf(ingredient.id to 0.0)),
            recipe.copy(edibleFractions = mapOf("missing-item" to 1.0)),
            recipe.copy(retentionFactors = listOf(NutritionRetention(ingredient.id, "missing-nutrient", 0.5, "fixture"))),
            recipe.copy(retentionFactors = listOf(NutritionRetention(ingredient.id, "energy_kcal", 1.1, "fixture"))),
            recipe.copy(retentionFactors = listOf(NutritionRetention(ingredient.id, "energy_kcal", 0.5, " "))),
            recipe.copy(retentionFactors = listOf(recipe.retentionFactors.first(), recipe.retentionFactors.first()))
        )
        invalid.forEach { value -> assertThrows(IllegalArgumentException::class.java) { NutritionValidation.recipe(value) } }
    }

    @Test fun legacyRecipeJsonKeepsItsOldShapeAndDefaults() {
        val old = JSONObject().put("name", "Legacy fixture").put("items", NutritionJson.array(listOf(NutritionJson.item(ingredient)))).put("notes", "original")
        val parsed = NutritionJson.recipe(old, "recipe-fixture")
        assertNull(parsed.yieldGrams)
        assertTrue(parsed.edibleFractions.isEmpty())
        assertTrue(parsed.retentionFactors.isEmpty())
        assertFalse(parsed.isTemplate)
        val encoded = NutritionJson.recipe(parsed)
        assertFalse(encoded.has("yieldGrams"))
        assertFalse(encoded.has("edibleFractions"))
        assertFalse(encoded.has("retentionFactors"))
        assertFalse(encoded.has("isTemplate"))
    }

    @Test fun processingMetadataRoundTripsButEditorIdentityNeverEntersJson() {
        val bound = recipe.copy(localVersion = 8, localOwnerId = "firebase:fixture")
        val encoded = NutritionJson.recipe(bound)
        val parsed = NutritionJson.recipe(encoded, recipe.id)
        assertEquals(recipe, parsed)
        assertFalse(encoded.has("localVersion"))
        assertFalse(encoded.has("localOwnerId"))
        assertThrows(IllegalArgumentException::class.java) {
            NutritionJson.recipe(JSONObject(encoded.toString()).put("isTemplate", "true"), recipe.id)
        }
    }

    @Test fun processingCannotTruncateAnOriginalNoteOrItsSources() {
        val oversized = recipe.copy(items = listOf(ingredient.copy(notes = "x".repeat(6000))))
        assertThrows(IllegalArgumentException::class.java) { NutritionRecipes.itemsForPortion(oversized, 200.0) }
        assertEquals(6000, oversized.items.single().notes.length)
    }

    @Test fun recipeCasRequiresTheSameOwnerVersionAndRecordIdentity() {
        val owner = "firebase:fixture"
        val bound = recipe.copy(localVersion = 3, localOwnerId = owner)
        val row = NutritionRecord(owner, "recipe", recipe.id, payloadJson = NutritionJson.recipe(recipe).toString(), editGeneration = 3)
        NutritionEditGuard.requireCurrent(owner, bound, row)
        assertEquals("local_changed", assertThrows(NutritionFailure::class.java) {
            NutritionEditGuard.requireCurrent(owner, bound, row.copy(editGeneration = 4))
        }.code)
        assertEquals("owner_changed", assertThrows(NutritionFailure::class.java) {
            NutritionEditGuard.requireCurrent(owner, bound.copy(localOwnerId = "firebase:another"), row)
        }.code)
        assertThrows(NutritionFailure::class.java) { NutritionEditGuard.requireCurrent(owner, bound, row.copy(deleted = true)) }
        assertThrows(NutritionFailure::class.java) { NutritionEditGuard.requireCurrent(owner, bound, row.copy(kind = "meal")) }
    }
}
