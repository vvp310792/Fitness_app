package com.fitnessapp.summary.nutrition

import com.fitnessapp.summary.data.DailySummary
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

/** Arithmetic/boundary fixtures only. Never inserted into a diary or model benchmark. */
class NutritionAnalyticsTest {
    private fun item(amount: Double?, id: String = "energy_kcal", unit: String = "kcal", quantity: Double = 100.0,
                     basis: Double = 100.0, kind: String = "food") = NutritionItem(name = "test fixture", quantity = quantity,
        basisQuantity = basis, sourceType = kind, nutrients = listOf(NutrientValue(id, id, unit, amount, "test")))
    private fun total(items: List<NutritionItem>, id: String = "energy_kcal") = NutritionAnalytics.totals(items).first { it.id == id }
    private fun meal(date: String, energy: Double?, status: String = "confirmed") = NutritionMeal(date = date, status = status, items = listOf(item(energy)))

    @Test fun missingIsNotZeroAndZeroRemainsKnown() {
        val n = total(listOf(item(0.0), item(null)))
        assertEquals(0.0, n.amount!!, 0.0); assertEquals(1, n.knownItems); assertEquals(2, n.totalItems)
        assertFalse(n.complete)
        assertNull(total(listOf(item(null))).amount)
        assertTrue(total(listOf(item(0.0))).complete)
    }
    @Test fun explicitServingBasisScalesOnceAndSupplementsStaySeparate() {
        val n = total(listOf(item(20.0, "magnesium_mg", "mg", 150.0),
            item(100.0, "magnesium_mg", "mg", 2.0, 1.0, "supplement")), "magnesium_mg")
        assertEquals(230.0, n.amount!!, 1e-9)
        assertEquals(30.0, n.foodAmount!!, 1e-9); assertEquals(200.0, n.supplementAmount!!, 1e-9)
    }
    @Test fun conflictingUnitsCannotProduceACompleteTotal() {
        val n = total(listOf(item(10.0, "vitamin_d_ug", "IU")), "vitamin_d_ug")
        assertNull(n.amount); assertTrue(n.unitConflict); assertFalse(n.complete)
    }
    @Test fun netAndTotalCarbsRemainIndependent() {
        val values = NutritionAnalytics.totals(listOf(item(12.0, "carbohydrate_g", "g"), item(7.0, "available_carbohydrate_g", "g")))
        assertEquals(12.0, values.first { it.id == "carbohydrate_g" }.amount!!, 0.0)
        assertEquals(7.0, values.first { it.id == "available_carbohydrate_g" }.amount!!, 0.0)
        assertFalse(values.first { it.id == "carbohydrate_g" }.complete)
    }
    @Test fun draftsAndPartiallyLoggedDaysAreExcludedFromMainAverage() {
        val days = NutritionAnalytics.days(listOf(meal("2026-11-20", 100.0), meal("2026-11-21", 400.0),
            meal("2026-11-22", 900.0, "draft")), listOf(NutritionDay("2026-11-20", true), NutritionDay("2026-11-21", false)))
        val period = NutritionAnalytics.period(days, "energy_kcal")
        assertEquals(100.0, period.average!!, 0.0); assertEquals(1, period.daysWithFullComposition)
        assertEquals(1, NutritionAnalytics.series(days, "energy_kcal").size)
        assertEquals(2, NutritionAnalytics.series(days, "energy_kcal", true).size)
    }
    @Test fun incompleteCompositionDoesNotMasqueradeAsDeficit() {
        val days = NutritionAnalytics.days(listOf(meal("2026-11-20", 100.0), meal("2026-11-20", null)), listOf(NutritionDay("2026-11-20", true)))
        assertNull(NutritionAnalytics.period(days, "energy_kcal").average)
        assertEquals(100.0, NutritionAnalytics.period(days, "energy_kcal").knownAverage!!, 0.0)
        assertTrue(NutritionAnalytics.series(days, "energy_kcal").isEmpty())
    }
    @Test fun balanceUsesTotalExpenditureOnceAndOnlyFinishedDays() {
        val today = LocalDate.of(2026, 12, 1)
        val dates = listOf(today.minusDays(1), today)
        val days = NutritionAnalytics.days(dates.map { meal(it.toString(), 2200.0) }, dates.map { NutritionDay(it.toString(), true) })
        val output = dates.map { DailySummary(it.toEpochDay(), totalCaloriesKcal = 2500, activeCaloriesKcal = 700) }
        val balance = NutritionAnalytics.balance(days, output, today)
        assertEquals(1, balance.size); assertEquals(-300f, balance.single().value, 0f)
    }
    @Test fun automaticEnergyNeedsSevenPastDaysAndHonorsManualOverride() {
        val today = LocalDate.of(2026, 12, 1)
        val days = (1..7).map { DailySummary(today.minusDays(it.toLong()).toEpochDay(), totalCaloriesKcal = 2400, activeCaloriesKcal = 800) }
        assertNull(NutritionAnalytics.targets(NutritionProfile(), days.take(6), emptyList(), today).energyKcal)
        val auto = NutritionAnalytics.targets(NutritionProfile(energyAdjustmentKcal = -200.0), days, emptyList(), today)
        assertEquals(2200.0, auto.energyKcal!!, 0.0); assertEquals(110.0, auto.proteinG!!, 0.0)
        val manual = NutritionAnalytics.targets(NutritionProfile(energyKcal = 2100.0), emptyList(), emptyList(), today)
        assertEquals(2100.0, manual.energyKcal!!, 0.0); assertTrue(manual.manualEnergy)
    }
    @Test fun referencesRequireAnExplicitProfileAndPreserveChemicalForms() {
        assertNull(NutritionReferences.target("fiber_g", NutritionProfile()))
        assertEquals(38.0, NutritionReferences.target("fiber_g", NutritionProfile(referenceProfile = "adult_male"))!!, 0.0)
        assertEquals(2600.0, NutritionReferences.target("potassium_mg", NutritionProfile(referenceProfile = "adult_female"))!!, 0.0)
        assertNull(NutritionReferences.target("folate_total_ug", NutritionProfile(referenceProfile = "adult_male")))
        assertNull(NutritionReferences.target("niacin_mg", NutritionProfile(referenceProfile = "adult_male")))
    }
    @Test fun magnesiumUpperLimitCountsSupplementsNotFood() {
        val profile = NutritionProfile(referenceProfile = "adult_male")
        val normal = total(listOf(item(1000.0, "magnesium_mg", "mg"), item(300.0, "magnesium_mg", "mg", kind = "supplement")), "magnesium_mg")
        assertFalse(NutritionReferences.limitNotice(normal, profile)!!.exceeded)
        val excess = total(listOf(item(null, "magnesium_mg", "mg"), item(400.0, "magnesium_mg", "mg", kind = "supplement")), "magnesium_mg")
        assertTrue(NutritionReferences.limitNotice(excess, profile)!!.exceeded)
        assertNull(NutritionReferences.limitNotice(excess, NutritionProfile()))
    }
    @Test fun vitaminAUlIsNeverAppliedToTotalRAE() {
        val profile = NutritionProfile(referenceProfile = "adult_male")
        assertNull(NutritionReferences.limitNotice(total(listOf(item(4000.0, "vitamin_a_rae_ug", "ug")), "vitamin_a_rae_ug"), profile))
        assertTrue(NutritionReferences.limitNotice(total(listOf(item(4000.0, "usda_1105", "ug")), "usda_1105"), profile)!!.exceeded)
    }
}
