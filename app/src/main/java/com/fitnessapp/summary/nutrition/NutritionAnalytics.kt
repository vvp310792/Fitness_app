package com.fitnessapp.summary.nutrition

import com.fitnessapp.summary.analytics.TrendPoint
import com.fitnessapp.summary.data.DailySummary
import com.fitnessapp.summary.sync.BodyDay
import java.time.LocalDate

/** Known contribution and its coverage are inseparable. An absent value is never zero. */
data class NutrientTotal(
    val id: String,
    val name: String,
    val unit: String,
    val amount: Double?,
    val foodAmount: Double?,
    val supplementAmount: Double?,
    val knownItems: Int,
    val totalItems: Int,
    val estimated: Boolean,
    val unitConflict: Boolean = false
) {
    val complete: Boolean get() = totalItems > 0 && knownItems == totalItems && !unitConflict
}

data class NutritionDayTotal(
    val date: String,
    val meals: Int,
    val complete: Boolean,
    val nutrients: List<NutrientTotal>
) {
    fun nutrient(id: String) = nutrients.firstOrNull { it.id == id }
}

data class NutritionPeriodValue(
    val id: String,
    val average: Double?,
    val daysWithFullComposition: Int,
    val completeDiaryDays: Int,
    val knownAverage: Double?,
    val daysWithKnownAmount: Int
)

data class NutritionTargets(
    val energyKcal: Double?,
    val proteinG: Double?,
    val fatG: Double?,
    val carbohydrateG: Double?,
    val fiberG: Double?,
    val expenditureDays: Int,
    val averageWeightKg: Double?,
    val weightChangeKg: Double?,
    val manualEnergy: Boolean
) {
    fun value(id: String): Double? = when (id) {
        "energy_kcal" -> energyKcal
        "protein_g" -> proteinG
        "fat_g" -> fatG
        "carbohydrate_g" -> carbohydrateG
        "fiber_g" -> fiberG
        else -> null
    }
}

object NutritionAnalytics {
    val coreIds = listOf("energy_kcal", "protein_g", "fat_g", "carbohydrate_g", "fiber_g")

    /** Arithmetic consistency of goal fields, not a claim that every food uses these factors. */
    fun macroTargetEnergy(targets: NutritionTargets): Double? {
        val p = targets.proteinG ?: return null
        val f = targets.fatG ?: return null
        val c = targets.carbohydrateG ?: return null
        return (4 * p + 9 * f + 4 * c).takeIf { it.isFinite() }
    }

    /** Accept only a single, explicit basis. No density/IU/DFE or net-carb guesses. */
    fun totals(items: List<NutritionItem>): List<NutrientTotal> {
        val actual = items.filter { it.quantity > 0 && it.quantity.isFinite() &&
            it.basisQuantity > 0 && it.basisQuantity.isFinite() }
        val ids = (coreIds + actual.flatMap { i -> i.nutrients.map { it.id } }).distinct()
        return ids.map { id ->
            val values = actual.map { i -> i to i.nutrients.firstOrNull { it.id == id } }
            val sample = values.firstNotNullOfOrNull { it.second }
            val definition = NutritionReferences.find(id)
            val unit = definition?.unit ?: sample?.unit.orEmpty()
            val conflict = values.any { (_, n) -> n != null && n.unit != unit }
            val known = values.mapNotNull { (item, n) ->
                val amount = n?.amount?.takeIf { it.isFinite() && it >= 0 && n.unit == unit }
                    ?: return@mapNotNull null
                val scaled = (amount * item.multiplier).takeIf { it.isFinite() } ?: return@mapNotNull null
                Triple(item, n, scaled)
            }
            val food = known.filter { it.first.sourceType == "food" }
            val supplements = known.filter { it.first.sourceType == "supplement" }
            NutrientTotal(id, definition?.name ?: sample?.name ?: id, unit,
                known.takeIf { it.isNotEmpty() }?.sumOf { it.third },
                food.takeIf { it.isNotEmpty() }?.sumOf { it.third },
                supplements.takeIf { it.isNotEmpty() }?.sumOf { it.third },
                known.size, actual.size,
                known.any { it.first.estimated || it.second.estimated }, conflict)
        }.sortedWith(compareBy<NutrientTotal> { NutritionReferences.order(it.id) }.thenBy { it.name })
    }

    fun days(meals: List<NutritionMeal>, days: List<NutritionDay>): List<NutritionDayTotal> {
        val confirmed = meals.filter { it.status == "confirmed" }.groupBy { it.date }
        val marks = days.associateBy { it.date }
        return (confirmed.keys + marks.keys).sorted().map { date ->
            val entries = confirmed[date].orEmpty()
            NutritionDayTotal(date, entries.size, marks[date]?.complete == true,
                totals(entries.flatMap { it.items }))
        }
    }

    /** The primary average requires both a finished diary and a complete composition. */
    fun period(days: List<NutritionDayTotal>, id: String): NutritionPeriodValue {
        val complete = days.filter { it.complete && it.meals > 0 }
        val known = complete.mapNotNull { it.nutrient(id) }.filter { it.amount != null }
        val full = known.filter { it.complete }
        return NutritionPeriodValue(id, full.mapNotNull { it.amount }.averageOrNull(), full.size,
            complete.size, known.mapNotNull { it.amount }.averageOrNull(), known.size)
    }

    fun series(days: List<NutritionDayTotal>, id: String, includePartial: Boolean = false): List<TrendPoint> =
        days.filter { includePartial || it.complete }.mapNotNull { day ->
            val n = day.nutrient(id) ?: return@mapNotNull null
            if (!includePartial && !n.complete) return@mapNotNull null
            n.amount?.takeIf { it.isFinite() }?.let {
                TrendPoint(LocalDate.parse(day.date).toEpochDay(), it.toFloat())
            }
        }

    /** A balance needs a finished intake day and a whole-day expenditure, never total+active. */
    fun balance(days: List<NutritionDayTotal>, expenditure: List<DailySummary>, today: LocalDate): List<TrendPoint> {
        val output = expenditure.associateBy { it.dateEpochDay }
        return days.filter { it.complete }.mapNotNull { day ->
            val epoch = LocalDate.parse(day.date).toEpochDay()
            if (epoch >= today.toEpochDay()) return@mapNotNull null
            val consumed = day.nutrient("energy_kcal")?.takeIf { it.complete }?.amount ?: return@mapNotNull null
            val burned = output[epoch]?.totalCaloriesKcal?.takeIf { it > 0 } ?: return@mapNotNull null
            TrendPoint(epoch, (consumed - burned).toFloat())
        }
    }

    /** Maintenance estimate from real completed days, with the user's explicit adjustment.
     * 20/30/50% is an editable starting distribution, not an inferred therapeutic prescription.
     * Weight trend is presented alongside targets; transient water changes never auto-cut intake.
     */
    fun targets(profile: NutritionProfile, expenditure: List<DailySummary>, body: List<BodyDay>, today: LocalDate): NutritionTargets {
        val end = today.toEpochDay() - 1
        val known = expenditure.filter { it.dateEpochDay in (end - 13)..end && it.totalCaloriesKcal > 0 }
        val measured = known.takeIf { it.size >= 7 }?.map { it.totalCaloriesKcal.toDouble() }?.average()
        val energy = profile.energyKcal ?: measured?.plus(profile.energyAdjustmentKcal)?.takeIf { it > 0 }
        val recentWeight = body.filter { it.day in (end - 27)..end && it.weightGrams > 0 }
        val old = recentWeight.filter { it.day in (end - 27)..(end - 21) }
        val fresh = recentWeight.filter { it.day in (end - 6)..end }
        val weightChange = if (old.size >= 3 && fresh.size >= 3)
            fresh.map { it.weightGrams / 1000.0 }.average() - old.map { it.weightGrams / 1000.0 }.average() else null
        return NutritionTargets(energy,
            profile.proteinG ?: energy?.times(0.20)?.div(4),
            profile.fatG ?: energy?.times(0.30)?.div(9),
            profile.carbohydrateG ?: energy?.times(0.50)?.div(4),
            profile.fiberG ?: NutritionReferences.target("fiber_g", profile), known.size,
            recentWeight.takeIf { it.isNotEmpty() }?.map { it.weightGrams / 1000.0 }?.average(),
            weightChange, profile.energyKcal != null)
    }

    private fun List<Double>.averageOrNull(): Double? = takeIf { it.isNotEmpty() }?.average()
}
