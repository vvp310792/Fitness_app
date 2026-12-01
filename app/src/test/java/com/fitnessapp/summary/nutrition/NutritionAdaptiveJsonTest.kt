package com.fitnessapp.summary.nutrition

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class NutritionAdaptiveJsonTest {
    private val p = NutritionAdaptivePolicy(true, -0.1, 0.1, 100.0, -500.0, 500.0, 7)
    private fun decision() = NutritionTargetDecision(UUID.randomUUID().toString(), "2026-12-01", 1000,
        goal = "maintain", policy = p, previousAdjustmentKcal = 0.0, nextAdjustmentKcal = -100.0,
        baselineKcal = 2000.0, previousTargetKcal = 2000.0, nextTargetKcal = 1900.0, inputFingerprint = "a".repeat(64),
        trainingCoverageConfirmed = true, evidence = NutritionAdaptiveEvidence("2026-11-03", "2026-11-30", 28, 28, 3,
            2000.0, 100.0, 103.0, 21.0, 1.0, 3, 3, "Fixture scale", 2, 2, 2, 3600.0, 3600.0, 1, 1))
    private fun rejects(block: () -> Unit) {
        try { block(); fail("Invalid wire data must be rejected") } catch (_: IllegalArgumentException) { }
    }

    @Test fun legacyProfileHasNoEnabledPolicyAndNeverSerializesOwnerTokens() {
        val legacy = NutritionJson.profile(JSONObject("""{"goal":"maintain","energyAdjustmentKcal":0,"proteinG":120}"""))
        assertNull(legacy.adaptivePolicy); assertNull(legacy.localOwnerId); assertEquals(0L, legacy.localVersion)
        val wire = NutritionJson.profile(legacy.copy(localOwnerId = "private-owner", localVersion = 18))
        assertFalse(wire.has("adaptivePolicy")); assertFalse(wire.has("localOwnerId")); assertFalse(wire.has("localVersion"))
        assertNull(NutritionJson.profile(wire.put("adaptivePolicy", JSONObject.NULL)).adaptivePolicy)
    }

    @Test fun enabledPolicyRoundTripsAndDisabledPartialRemainsUnconfigured() {
        val profile = NutritionProfile(adaptivePolicy = p)
        assertEquals(profile, NutritionJson.profile(NutritionJson.profile(profile)))
        val partial = NutritionAdaptivePolicy(stepKcal = 75.25)
        assertEquals(partial, NutritionAdaptiveJson.policy(NutritionAdaptiveJson.policy(partial)))
        assertEquals(NutritionAdaptivePolicy(), NutritionAdaptiveJson.policy(JSONObject()))
        assertEquals(partial.copy(stepKcal = null), NutritionAdaptiveJson.policy(JSONObject().put("stepKcal", JSONObject.NULL)))
    }

    @Test fun policyBooleansAndReviewIntervalsAreStrict() {
        rejects { NutritionAdaptiveJson.policy(JSONObject().put("enabled", 1)) }
        rejects { NutritionAdaptiveJson.policy(JSONObject().put("enabled", "true")) }
        rejects { NutritionAdaptiveJson.policy(JSONObject().put("reviewIntervalDays", 7.0)) }
        rejects { NutritionAdaptiveJson.policy(JSONObject().put("stepKcal", "100")) }
        rejects { NutritionAdaptiveJson.policy(NutritionAdaptiveJson.policy(p).put("trendMinKgPerWeek", 0.2)) }
    }

    @Test fun historicalDecisionIsIndependentFromCurrentProfileAndPreservesEvidence() {
        val accepted = decision()
        val wire = NutritionAdaptiveJson.decision(accepted)
        assertFalse(wire.has("id")); assertFalse(wire.has("ownerId")); assertFalse(wire.has("localVersion"))
        val changedProfile = NutritionProfile(adaptivePolicy = NutritionAdaptivePolicy(false), energyKcal = 2200.0)
        NutritionValidation.profile(changedProfile)
        assertEquals(accepted, NutritionAdaptiveJson.decision(JSONObject(wire.toString()), accepted.id))
        val row = NutritionMerge.wireRecord("fixture-owner", JSONObject().put("kind", "target_decision").put("id", accepted.id)
            .put("revision", 1).put("deleted", false).put("payload", wire))
        assertEquals("target_decision", row.kind)
        assertEquals(accepted, NutritionAdaptiveJson.decision(JSONObject(row.payloadJson), row.id))
    }

    @Test fun decisionRequiresExplicitCoverageValidDatesAndStrictCounts() {
        val accepted = decision()
        rejects { NutritionAdaptiveJson.decision(NutritionAdaptiveJson.decision(accepted).put("trainingCoverageConfirmed", 1), accepted.id) }
        rejects { NutritionAdaptiveValidation.decision(accepted.copy(trainingCoverageConfirmed = false)) }
        rejects { NutritionAdaptiveValidation.decision(accepted.copy(date = accepted.evidence.windowEnd)) }
        rejects { NutritionAdaptiveValidation.decision(accepted.copy(nextAdjustmentKcal = 0.0)) }
        rejects { NutritionAdaptiveValidation.decision(accepted.copy(nextAdjustmentKcal = -100.01)) }
        val badCount = NutritionAdaptiveJson.decision(accepted)
        badCount.getJSONObject("evidence").put("registeredEnergyDays", 28.0)
        rejects { NutritionAdaptiveJson.decision(badCount, accepted.id) }
        rejects { NutritionAdaptiveValidation.decision(accepted.copy(evidence = accepted.evidence.copy(trainingKnownDurationEpisodes = 1))) }
    }

    @Test fun auditRejectsUnknownFieldsAndContradictoryArithmetic() {
        val d = decision()
        rejects { NutritionAdaptiveJson.policy(NutritionAdaptiveJson.policy(p).put("privateOwner", "fixture")) }
        rejects { NutritionAdaptiveJson.decision(NutritionAdaptiveJson.decision(d).put("ownerId", "fixture"), d.id) }
        rejects { NutritionAdaptiveJson.evidence(NutritionAdaptiveJson.evidence(d.evidence).put("unknown", 1)) }
        rejects { NutritionAdaptiveValidation.decision(d.copy(nextTargetKcal = 1901.0)) }
        rejects { NutritionAdaptiveValidation.decision(d.copy(evidence = d.evidence.copy(weightTrendKgPerWeek = -1.0))) }
        rejects { NutritionAdaptiveValidation.decision(d.copy(nextAdjustmentKcal = 100.0, nextTargetKcal = 2100.0)) }
        rejects { NutritionAdaptiveValidation.decision(d.copy(evidence = d.evidence.copy(weightEndKg = 100.0, weightTrendKgPerWeek = 0.0))) }
        rejects { NutritionAdaptiveValidation.decision(d.copy(baselineKcal = 100.0, previousTargetKcal = 100.0, nextTargetKcal = 1e-12)) }
        NutritionAdaptiveValidation.decision(d.copy(nextTargetKcal = d.nextTargetKcal + 1e-10))
    }
}
