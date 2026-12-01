package com.fitnessapp.summary.plan

import org.junit.Assert.*
import org.junit.Test

class TrainingPlanContractTest {
    private fun fields() = TrainingPlanContract.toFields(UID_A, 3L, plan("x"), 42L, TrainingPlanContract.BY_APP).toMutableMap<String, Any?>()

    private fun rejected(f: Map<String, Any?>) = TrainingPlanContract.fromFields(UID_A, f) is TrainingPlanContract.Read.Rejected

    @Test fun roundTrip() {
        val r = TrainingPlanContract.fromFields(UID_A, fields()) as TrainingPlanContract.Read.Ok
        assertEquals(3L, r.remote.revision)
        assertEquals(plan("x"), r.remote.plan)
        assertEquals(42L, r.remote.updatedAtMillis)
        assertEquals("app", r.remote.updatedBy)
    }

    @Test fun missingDocument() {
        assertSame(TrainingPlanContract.Read.Missing, TrainingPlanContract.fromFields(UID_A, null))
    }

    @Test fun ownerMismatchRejected() {
        assertTrue(TrainingPlanContract.fromFields(UID_B, fields()) is TrainingPlanContract.Read.Rejected)
    }

    @Test fun tamperedPayloadRejected() {
        val f = fields()
        f[TrainingPlanContract.F_PAYLOAD] = plan("y").encode()
        assertTrue(rejected(f))
    }

    @Test fun badSchemaRevisionAndPayloadRejected() {
        assertTrue(rejected(fields().apply { this[TrainingPlanContract.F_SCHEMA] = 2L }))
        assertTrue(rejected(fields().apply { remove(TrainingPlanContract.F_SCHEMA) }))
        assertTrue(rejected(fields().apply { this[TrainingPlanContract.F_REVISION] = 0L }))
        assertTrue(rejected(fields().apply { remove(TrainingPlanContract.F_REVISION) }))
        assertTrue(rejected(fields().apply { remove(TrainingPlanContract.F_SHA) }))
        val bad = "{\"schemaVersion\":1,\"title\":\"\",\"note\":\"\",\"days\":[]}"
        assertTrue(rejected(fields().apply {
            this[TrainingPlanContract.F_PAYLOAD] = bad
            this[TrainingPlanContract.F_SHA] = TrainingPlanContract.sha256(bad)
        }))
    }

    @Test fun rejectionKeepsRevisionForRepair() {
        val r = TrainingPlanContract.fromFields(UID_A, fields().apply { remove(TrainingPlanContract.F_SHA) })
        assertEquals(3L, (r as TrainingPlanContract.Read.Rejected).revision)
    }

    @Test fun shaIsOfExactPayloadBytes() {
        // Значение сверяется с ПК-стороной (tools/test_training_plan_contract.py) — тот же вход, та же сумма.
        assertEquals(
            "2c26b46b68ffc68ff99b453c1d30413413422d706483bfa0f98a5e886266e7ae",
            TrainingPlanContract.sha256("foo"),
        )
    }
}
