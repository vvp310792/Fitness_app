package com.fitnessapp.summary.nutrition

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Protocol boundary tests, not fabricated dietary observations or model benchmarks. */
class NutritionJsonTest {
    @Test fun unknownIsNotMeasuredZero() {
        val unknown = NutrientValue("fiber_g", "Клетчатка", "g", null)
        assertNull(NutritionJson.nutrient(NutritionJson.nutrient(unknown)).amount)
        assertEquals(0.0, NutritionJson.nutrient(NutritionJson.nutrient(unknown.copy(amount = 0.0))).amount!!, 0.0)
    }

    @Test fun explicitServingBasisSurvivesRoundTrip() {
        val item = NutritionItem(name = "Проверка единиц этикетки", quantity = 2.0, basisQuantity = 1.0, basisUnit = "unit", sourceType = "supplement")
        val parsed = NutritionJson.item(NutritionJson.item(item))
        assertEquals("unit", parsed.basisUnit)
        assertEquals(1.0, parsed.basisQuantity, 0.0)
        assertEquals(2.0, parsed.multiplier, 0.0)
    }

    @Test fun nutrientStringsAreNotSilentlyParsedAsMeasurements() {
        val j = JSONObject("""{"id":"fiber_g","name":"Клетчатка","unit":"g","amount":"неизвестно"}""")
        assertThrows(IllegalArgumentException::class.java) { NutritionJson.nutrient(j) }
    }

    @Test fun photoWireNeverContainsLocalPathOrUri() {
        val encoded = NutritionJson.photo(NutritionPhoto(fileName = "/private/device/path.jpg")).toString()
        assertFalse(encoded.contains("fileName"))
        assertFalse(encoded.contains("private"))
        assertFalse(encoded.contains("uri"))
    }

    @Test fun zeroPortionIsAllowedOnlyInDraft() {
        val draft = NutritionMeal(items = listOf(NutritionItem(name = "Неуточнённая порция", quantity = 0.0)))
        NutritionValidation.meal(draft)
        assertThrows(IllegalArgumentException::class.java) { NutritionValidation.meal(draft.copy(status = "confirmed")) }
    }

    @Test fun duplicateNutrientAndNonfiniteQuantityAreRejected() {
        val value = NutrientValue("fiber_g", "Клетчатка", "g", null)
        assertThrows(IllegalArgumentException::class.java) {
            NutritionValidation.item(NutritionItem(name = "Проверка", nutrients = listOf(value, value)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            NutritionValidation.item(NutritionItem(name = "Проверка", quantity = Double.NaN))
        }
    }

    @Test fun secureEndpointDoesNotAcceptCredentialsOrHttp() {
        assertEquals("https://nutrition.example/private", NutritionApi.normalizeEndpoint(" https://nutrition.example/private/ "))
        assertThrows(IllegalArgumentException::class.java) { NutritionApi.normalizeEndpoint("http://nutrition.example") }
        assertThrows(IllegalArgumentException::class.java) { NutritionApi.normalizeEndpoint("https://user:password@nutrition.example") }
        assertThrows(IllegalArgumentException::class.java) { NutritionApi.normalizeEndpoint("https://nutrition.example?token=x") }
    }

    @Test fun unsupportedTimeAndManualTargetCannotPoisonSyncQueue() {
        assertThrows(IllegalArgumentException::class.java) {
            NutritionValidation.meal(NutritionMeal(time = "12:15:42"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            NutritionValidation.profile(NutritionProfile(energyKcal = 20001.0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            NutritionValidation.profile(NutritionProfile(nutrientTargets = mapOf("invalid field name" to 1.0)))
        }
    }
}
