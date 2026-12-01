package com.fitnessapp.summary.nutrition

import com.fitnessapp.summary.data.DailySummary
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

/** Deliberately synthetic arithmetic fixtures, not personal targets or nutritional benchmarks. */
class NutritionAdaptiveTest {
    private val today = LocalDate.of(2026, 12, 1)
    private val owner = "adaptive-test-owner"
    private val start = today.minusDays(28).toEpochDay()
    private val policy = NutritionAdaptivePolicy(true, -0.1, 0.1, 100.0, -500.0, 500.0, 7)
    private val profile = NutritionProfile(adaptivePolicy = policy, localOwnerId = owner, localVersion = 1)
    private val days = (0..27).map { offset ->
        NutritionDayTotal(LocalDate.ofEpochDay(start + offset).toString(), 1, true,
            listOf(NutrientTotal("energy_kcal", "Fixture energy", "kcal", 2000.0, 2000.0, null, 1, 1, false)))
    }
    private fun fitness(change: Double = 3.0): NutritionAdaptiveFitness = NutritionAdaptiveFitness(owner,
        (0..27).map { NutritionEnergyObservation(start + it, 2000.0) },
        listOf(0, 1, 2).map { NutritionWeightObservation(start + it, 100.0, "Fixture scale") } +
            listOf(21, 22, 23).map { NutritionWeightObservation(start + it, 100.0 + change, "Fixture scale") },
        listOf(NutritionTrainingObservation("fixture-early", start + 2, "RUNNING", 3600.0, false),
            NutritionTrainingObservation("fixture-late", start + 23, "RUNNING", 3600.0, false)), true)
    private fun review(p: NutritionProfile = profile, d: List<NutritionDayTotal> = days,
                       f: NutritionAdaptiveFitness = fitness(), history: List<NutritionTargetDecision> = emptyList(),
                       confirmed: Boolean = true) = NutritionAdaptive.evaluate(p, d, f, history, today, confirmed)
    private fun blocked(r: NutritionAdaptiveReview, fragment: String) {
        assertNull(r.proposal)
        assertTrue("Expected reason containing '$fragment': ${r.reasons}", r.reasons.any { fragment in it })
    }
    private fun rejects(block: () -> Unit) {
        try { block(); fail("Must reject an invalid explicit rule") } catch (_: IllegalArgumentException) { }
    }

    @Test fun noPolicyAndDisabledPartialPolicyNeverInventNumbers() {
        assertNull(NutritionProfile().adaptivePolicy)
        assertEquals(NutritionAdaptivePolicy(), NutritionAdaptivePolicy(enabled = false))
        blocked(review(p = profile.copy(adaptivePolicy = null)), "не настроена")
        val partial = NutritionAdaptivePolicy(stepKcal = 50.0)
        NutritionAdaptiveValidation.policy(partial)
        blocked(review(p = profile.copy(adaptivePolicy = partial)), "выключена")
        rejects { NutritionAdaptiveValidation.policy(partial.copy(enabled = true), "maintain", 0.0) }
    }

    @Test fun enabledPolicyMustAgreeWithGoalAndExplicitBounds() {
        NutritionAdaptiveValidation.policy(policy, "maintain", 0.0)
        NutritionAdaptiveValidation.policy(policy.copy(trendMinKgPerWeek = -0.4, trendMaxKgPerWeek = -0.2), "lose", 0.0)
        NutritionAdaptiveValidation.policy(policy.copy(trendMinKgPerWeek = 0.2, trendMaxKgPerWeek = 0.4), "gain", 0.0)
        rejects { NutritionAdaptiveValidation.policy(policy, "lose", 0.0) }
        rejects { NutritionAdaptiveValidation.policy(policy, "gain", 0.0) }
        rejects { NutritionAdaptiveValidation.policy(policy.copy(lowerAdjustmentKcal = 1.0), "maintain", 0.0) }
        rejects { NutritionAdaptiveValidation.policy(policy.copy(stepKcal = 0.0), "maintain", 0.0) }
        rejects { NutritionAdaptiveValidation.policy(policy.copy(reviewIntervalDays = 0), "maintain", 0.0) }
        rejects { NutritionAdaptiveValidation.policy(policy.copy(trendMinKgPerWeek = Double.NaN)) }
    }

    @Test fun weightRateUsesActualMeanDatesAndTotalExpenditureOnce() {
        val irregular = fitness().copy(weights = listOf(0, 1, 6).map { NutritionWeightObservation(start + it, 100.0, "Fixture scale") } +
            listOf(22, 25, 27).map { NutritionWeightObservation(start + it, 102.0, "Fixture scale") })
        val d = requireNotNull(review(f = irregular).proposal).decision
        val elapsed = (22.0 + 25 + 27) / 3 - (0.0 + 1 + 6) / 3
        assertEquals(elapsed, d.evidence.weightElapsedDays, 1e-9)
        assertEquals(2.0 * 7 / elapsed, d.evidence.weightTrendKgPerWeek, 1e-12)
        assertEquals(2000.0, d.baselineKcal, 0.0)
        assertEquals(1900.0, d.nextTargetKcal, 0.0)
        assertEquals(3600.0, d.evidence.trainingSecondsFirstWeek, 0.0)
        assertEquals(3600.0, d.evidence.trainingSecondsLastWeek, 0.0)
        assertTrue(d.trainingCoverageConfirmed)
    }

    @Test fun stepHasCorrectDirectionAndNeverExceedsConfiguredBounds() {
        assertEquals(-100.0, requireNotNull(review(f = fitness(3.0)).proposal).decision.nextAdjustmentKcal, 0.0)
        assertEquals(100.0, requireNotNull(review(f = fitness(-3.0)).proposal).decision.nextAdjustmentKcal, 0.0)
        val stable = review(f = fitness(0.0))
        assertTrue(stable.withinRange); assertNull(stable.proposal); assertTrue(stable.reasons.isEmpty())
        val clamped = requireNotNull(review(p = profile.copy(energyAdjustmentKcal = -450.0)).proposal).decision
        assertEquals(-500.0, clamped.nextAdjustmentKcal, 0.0)
        blocked(review(p = profile.copy(energyAdjustmentKcal = -500.0)), "граница")
        val decimal = requireNotNull(review(p = profile.copy(energyAdjustmentKcal = 0.1,
            adaptivePolicy = policy.copy(stepKcal = 0.2)), f = fitness(-3.0)).proposal).decision
        assertEquals(0.3, decimal.nextAdjustmentKcal, 0.0)
        NutritionAdaptiveValidation.decision(decimal)
    }

    @Test fun incompleteDaysUnknownEnergyAndUnconfirmedCoverageBlockRecommendations() {
        blocked(review(confirmed = false), "не подтверждена")
        blocked(review(f = fitness().copy(expenditure = fitness().expenditure.dropLast(1))), "27 из 28")
        blocked(review(d = days.mapIndexed { i, d -> if (i == 0) d.copy(complete = false) else d }), "27 из 28")
        blocked(review(d = days.mapIndexed { i, d -> if (i == 0) d.copy(nutrients = d.nutrients.map {
            it.copy(amount = null, knownItems = 0)
        }) else d }), "27 из 28")
        val explicitZero = days.mapIndexed { i, d -> if (i == 0) d.copy(nutrients = d.nutrients.map {
            it.copy(amount = 0.0, foodAmount = 0.0, estimated = true)
        }) else d }
        val decision = requireNotNull(review(d = explicitZero).proposal).decision
        assertEquals(1, decision.evidence.estimatedIntakeDays)
        assertEquals(27 * 2000.0 / 28, decision.evidence.meanIntakeKcal, 1e-9)
    }

    @Test fun canonicalTrainingMustBeReadableUnambiguousAndHaveKnownDurations() {
        val f = fitness()
        blocked(review(f = f.copy(canonicalReady = false)), "Данные тренировок")
        for (seconds in listOf(null, 0.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            blocked(review(f = f.copy(training = f.training.mapIndexed { i, t -> if (i == 0) t.copy(seconds = seconds) else t })), "неизвестна длительность")
        }
        blocked(review(f = f.copy(training = f.training.mapIndexed { i, t -> if (i == 0) t.copy(ambiguous = true) else t })), "неоднозначные")
        blocked(review(f = f.copy(training = f.training.mapIndexed { i, t -> if (i == 0) t.copy(sport = "CYCLING") else t })), "Набор видов")
        val noTraining = review(f = f.copy(training = emptyList()))
        assertNotNull(noTraining.proposal)
        assertEquals(0, noTraining.facts.trainingDays)
        blocked(review(f = f.copy(training = emptyList()), confirmed = false), "не означает отдых")
    }

    @Test fun weightDatesAndSourcesMustBeComparable() {
        val f = fitness()
        blocked(review(f = f.copy(weights = f.weights.drop(1))), "минимум 3")
        blocked(review(f = f.copy(weights = f.weights.mapIndexed { i, w -> if (i == 0) w.copy(source = "Other scale") else w })), "сопоставимого источника")
        blocked(review(f = f.copy(weights = f.weights + f.weights.first())), "одну дату")
        blocked(review(f = f.copy(weights = f.weights.map { it.copy(kilograms = 501.0) })), "минимум 3")
    }

    @Test fun consentFingerprintChangesWithEveryDecisionRelevantInput() {
        val original = review()
        assertEquals(original.fingerprint, review(confirmed = false).fingerprint)
        val f = fitness()
        val variants = listOf(
            review(p = profile.copy(localVersion = 2)),
            review(p = profile.copy(localOwnerId = "other"), f = f.copy(ownerId = "other")),
            review(f = f.copy(expenditure = f.expenditure.mapIndexed { i, e -> if (i == 0) e.copy(totalKcal = 2001.0) else e })),
            review(f = f.copy(weights = f.weights.mapIndexed { i, w -> if (i == 0) w.copy(kilograms = 100.1) else w })),
            review(f = f.copy(training = f.training.mapIndexed { i, t -> if (i == 0) t.copy(seconds = 3700.0) else t })),
            review(d = days.mapIndexed { i, d -> if (i == 0) d.copy(nutrients = d.nutrients.map { it.copy(estimated = true) }) else d }),
            NutritionAdaptive.evaluate(profile, days, f, emptyList(), today.plusDays(1), true))
        variants.forEach { assertNotEquals(original.fingerprint, it.fingerprint) }
    }

    @Test fun manualEnergyAndUserReviewIntervalTakePriority() {
        blocked(review(p = profile.copy(energyKcal = 1800.0)), "ручная цель")
        val accepted = requireNotNull(review().proposal).decision
        blocked(review(history = listOf(accepted)), "Следующий пересмотр")
        val earlier = accepted.copy(date = today.minusDays(7).toString(), evidence = accepted.evidence.copy(
            windowStart = today.minusDays(35).toString(), windowEnd = today.minusDays(8).toString()))
        NutritionAdaptiveValidation.decision(earlier)
        assertNotNull(NutritionAdaptive.evaluate(profile, days, fitness(),
            listOf(earlier), today, true).proposal)
        blocked(review(f = fitness().copy(ownerId = "another-account")), "Аккаунт")
    }

    @Test fun targetsPreserveManualMacrosAndExposeTheirIndependentEnergySum() {
        val p = profile.copy(proteinG = 120.0, fatG = 80.0, carbohydrateG = 200.0, energyAdjustmentKcal = -100.0)
        val totals = (1..28).map { DailySummary(today.minusDays(it.toLong()).toEpochDay(), totalCaloriesKcal = 2000, activeCaloriesKcal = 600) }
        val targets = NutritionAnalytics.targets(p, totals, emptyList(), today)
        assertEquals(1900.0, targets.energyKcal!!, 0.0)
        assertEquals(120.0, targets.proteinG!!, 0.0)
        assertEquals(80.0, targets.fatG!!, 0.0)
        assertEquals(200.0, targets.carbohydrateG!!, 0.0)
        assertEquals(2000.0, NutritionAnalytics.macroTargetEnergy(targets)!!, 0.0)
    }
}
