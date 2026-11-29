package com.fitnessapp.summary.scale

import com.fitnessapp.summary.data.ScaleMeasurement
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

internal data class ScaleMergePlan(
    val upserts: List<ScaleMeasurement>,
    val added: Int,
    val duplicates: Int,
    val conflicts: Int
)

/** Preserve different weights at distinct instants, and do not overwrite a
 * conflicting exact key from another source. Never blend body-composition fields. */
internal fun planScaleMerge(
    existing: List<ScaleMeasurement>, incoming: List<ScaleMeasurement>, window: Long
): ScaleMergePlan {
    val current = existing.associateBy { it.timestampMillis }.toMutableMap()
    val changes = linkedMapOf<Long, ScaleMeasurement>()
    var added = 0
    var duplicates = 0
    var conflicts = 0
    fun rank(s: ScaleMeasurement) = when (s.source) {
        ScaleMeasurement.SOURCE_ZEPP -> 0
        ScaleMeasurement.SOURCE_ZEPP_FILE -> 1
        ScaleMeasurement.SOURCE_HEALTH_CONNECT -> 2
        else -> 3
    }
    fun richness(s: ScaleMeasurement) = listOf(
        s.bmi.toDouble(), s.bodyFatPercent.toDouble(), s.bodyWaterPercent.toDouble(),
        s.boneMassGrams.toDouble(), s.muscleMassGrams.toDouble(),
        s.basalMetabolismKcal.toDouble(), s.proteinPercent.toDouble(), s.impedance.toDouble()
    ).count { it > 0 }
    for (row in incoming.sortedBy { it.timestampMillis }) {
        if (row.weightGrams !in 10000..500000) continue
        val key = row.timestampMillis
        val exact = current[key]
        if (exact != null) {
            if (exact.source != row.source && exact.weightGrams != row.weightGrams) {
                conflicts++
                continue
            }
            duplicates++
            val selected = when {
                exact.source == row.source && exact.weightGrams != row.weightGrams -> row
                rank(row) < rank(exact) -> row
                rank(row) > rank(exact) -> exact
                richness(row) >= richness(exact) -> row
                else -> exact
            }
            val preserved = selected.copy(garminUploadedAtMillis = exact.garminUploadedAtMillis)
            if (preserved != exact) {
                changes[key] = preserved
                current[key] = preserved
            }
            continue
        }
        if (current.values.any { other ->
                other.source != row.source &&
                    other.weightGrams == row.weightGrams &&
                    abs(other.timestampMillis - key) <= window
            }) {
            duplicates++
            continue
        }
        changes[key] = row
        current[key] = row
        added++
    }
    return ScaleMergePlan(changes.values.toList(), added, duplicates, conflicts)
}

internal fun weightReadNote(source: String, received: Long?, saved: Long?): String {
    fun date(value: Long) = Instant.ofEpochMilli(value).atZone(ZoneId.systemDefault()).toLocalDate().toString()
    return if (received != null) "$source: получены измерения до ${date(received)}"
    else "$source: в запрошенном интервале измерений нет" +
        (saved?.let { ", последнее сохранённое ${date(it)}" } ?: "")
}
