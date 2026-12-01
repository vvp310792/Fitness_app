package com.fitnessapp.summary.nutrition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class NutritionEditGuardTest {
    private val owner = "firebase:test-owner"
    private val meal = NutritionMeal(id = "meal", localVersion = 4, localOwnerId = owner)
    private val row = NutritionRecord(owner, "meal", meal.id, meal.date, "{}", localGeneration = 4, editGeneration = 4)

    @Test fun editorCanSaveCurrentVersion() {
        NutritionEditGuard.requireCurrent(owner, meal, row)
    }

    @Test fun staleEditorCannotOverwriteRecognitionResult() {
        val error = assertThrows(NutritionFailure::class.java) {
            NutritionEditGuard.requireCurrent(owner, meal, row.copy(localGeneration = 5, editGeneration = 5))
        }
        assertEquals("local_changed", error.code)
    }

    @Test fun lateEditorCannotRecreateDeletedRecord() {
        assertThrows(NutritionFailure::class.java) {
            NutritionEditGuard.requireCurrent(owner, meal, row.copy(deleted = true))
        }
    }

    @Test fun lateCallbackCannotWriteAnotherAccount() {
        val error = assertThrows(NutritionFailure::class.java) {
            NutritionEditGuard.requireCurrent("firebase:another", meal.copy(localVersion = 0), null)
        }
        assertEquals("owner_changed", error.code)
    }

    @Test fun runtimeOwnerAndVersionNeverLeavePhone() {
        val wire = NutritionJson.meal(meal)
        assertFalse(wire.has("localVersion"))
        assertFalse(wire.has("localOwnerId"))
        assertEquals(0L, NutritionJson.meal(wire).localVersion)
    }
}
