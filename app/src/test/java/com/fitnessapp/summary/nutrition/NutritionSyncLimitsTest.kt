package com.fitnessapp.summary.nutrition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NutritionSyncLimitsTest {
    private fun mutation(id: String, payload: String) = NutritionMutation(id, "owner", "meal", id, 0, 1, false, payload)

    @Test fun backfillUsesTwoImmutableMutationsAtATime() {
        val outbox = (1..100).map { mutation("mutation-$it", "{}") }
        assertEquals(outbox.take(2), NutritionSyncLimits.batch(outbox))
        assertEquals(100, outbox.size)
    }

    @Test fun utf8BudgetReducesBatchWithoutChangingMutationIdentity() {
        val first = mutation("first", "Ж".repeat(1_020_000))
        val second = mutation("second", first.payloadJson)
        assertEquals(listOf(first), NutritionSyncLimits.batch(listOf(first, second)))
    }

    @Test fun oversizedLocalSnapshotFailsBeforeEnteringOutbox() {
        assertThrows(NutritionFailure::class.java) {
            NutritionSyncLimits.requireSnapshotFits("Я".repeat(1_000_000))
        }
    }
}
