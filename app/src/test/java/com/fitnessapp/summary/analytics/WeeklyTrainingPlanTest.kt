package com.fitnessapp.summary.analytics

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WeeklyTrainingPlanTest {
    private fun payload(days: List<Int> = (1..7).toList(), version: Int = 1): String {
        val rows = JSONArray()
        days.forEach { rows.put(JSONObject().put("weekday", it).put("morning", "Strength").put("evening", "Rest")) }
        return JSONObject().put("schemaVersion", version).put("title", "Plan").put("note", "Note").put("days", rows).toString()
    }
    @Test fun valid() {
        val plan = WeeklyTrainingPlan.decode(payload((1..7).reversed().toList()))
        assertNotNull(plan)
        assertEquals((1..7).toList(), plan!!.days.map { it.weekday })
    }
    @Test fun rejectsInvalid() {
        assertNull(WeeklyTrainingPlan.decode(payload(version = 2)))
        assertNull(WeeklyTrainingPlan.decode(payload((1..6).toList())))
        assertNull(WeeklyTrainingPlan.decode(payload(listOf(1,2,3,4,5,6,6))))
        assertNull(WeeklyTrainingPlan.decode("not json"))
        assertNull(WeeklyTrainingPlan.decode("x".repeat(65537)))
    }
}
