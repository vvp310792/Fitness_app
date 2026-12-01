package com.fitnessapp.summary.nutrition

import com.fitnessapp.summary.FitnessSummaryApp
import com.fitnessapp.summary.analytics.ArchiveResult
import com.fitnessapp.summary.data.DailySummary
import com.fitnessapp.summary.data.DayView
import com.fitnessapp.summary.sync.BodyDay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import java.time.LocalDate

object NutritionAdaptiveInputs {
    fun from(owner: String, expenditure: List<DailySummary>, body: List<BodyDay>, archive: ArchiveResult?): NutritionAdaptiveFitness =
        NutritionAdaptiveFitness(owner, expenditure.map { NutritionEnergyObservation(it.dateEpochDay, it.totalCaloriesKcal.toDouble()) },
            body.map { NutritionWeightObservation(it.day, it.weightGrams / 1000.0, it.source) },
            archive?.episodes.orEmpty().map {
                NutritionTrainingObservation(it.episode.primary.key, it.primary.day, it.primary.session.sport.name,
                    it.durationSeconds?.toDouble(), it.episode.ambiguous)
            }, archive?.canonicalStored == true)

    /** Re-read the verified streams at confirmation time; a captured UI list is not a freshness check. */
    suspend fun read(app: FitnessSummaryApp, owner: String, today: LocalDate): NutritionAdaptiveFitness {
        val from = today.minusDays(28).toEpochDay(); val to = today.minusDays(1).toEpochDay()
        val read = app.unifiedRead
        val energy = combine(read.observeHealthDays(from, to, waitForSnapshot = true), read.observeGarminDays(from, to, waitForSnapshot = true),
            read.observeGarminSleeps(from, to, waitForSnapshot = true), app.database.fitDayDao().observeRange(from, to)) { h, g, s, f ->
            DayView.mergeRange(h.map { it.summary }, g, s, f)
        }
        return combine(energy, read.observeBodyDays(from, to, waitForSnapshot = true), read.observeArchive()) { e, b, a -> NutritionAdaptiveInputs.from(owner, e, b, a) }.first()
    }
}
