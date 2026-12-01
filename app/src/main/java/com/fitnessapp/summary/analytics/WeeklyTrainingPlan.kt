package com.fitnessapp.summary.analytics

import org.json.JSONObject

data class PlannedTrainingDay(val weekday: Int, val morning: String, val evening: String)
data class WeeklyTrainingPlan(val title: String, val days: List<PlannedTrainingDay>, val note: String) {
    companion object {
        const val MAX_BYTES = 65536
        fun decode(raw: String?): WeeklyTrainingPlan? {
            if (raw == null || raw.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return null
            return try {
                val root = JSONObject(raw)
                if (root.opt("schemaVersion") != 1) return null
                fun clean(obj: JSONObject, key: String, max: Int): String? =
                    (obj.opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= max }
                val title = clean(root, "title", 120) ?: return null
                val note = clean(root, "note", 1500) ?: return null
                val rows = root.getJSONArray("days")
                if (rows.length() != 7) return null
                val days = (0 until rows.length()).map { i ->
                    val row = rows.getJSONObject(i)
                    val day = (row.opt("weekday") as? Int)?.takeIf { it in 1..7 } ?: return null
                    PlannedTrainingDay(day, clean(row, "morning", 240) ?: return null,
                        clean(row, "evening", 240) ?: return null)
                }.sortedBy { it.weekday }
                if (days.map { it.weekday } != (1..7).toList()) return null
                WeeklyTrainingPlan(title, days, note)
            } catch (_: Exception) { null }
        }
    }
}
