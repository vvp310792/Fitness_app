package com.fitnessapp.summary.analytics

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

// Фикстуры — обезличенные заглушки, не чьё-то реальное расписание.
class WeeklyTrainingPlanTest {
    private fun payload(
        days: List<Int> = (1..7).toList(), version: Int = 1, title: Any? = "Plan",
        morning: Any? = "Strength", note: Any? = "Note",
    ): String {
        val rows = JSONArray()
        days.forEach { rows.put(JSONObject().put("weekday", it).putOpt("morning", morning).put("evening", "Rest")) }
        return JSONObject().put("schemaVersion", version).putOpt("title", title).putOpt("note", note).put("days", rows).toString()
    }

    private fun invalid(raw: String?) = WeeklyTrainingPlan.parse(raw) is WeeklyTrainingPlan.Parse.Invalid

    @Test fun valid() {
        val plan = WeeklyTrainingPlan.decode(payload((1..7).reversed().toList()))
        assertNotNull(plan)
        assertEquals((1..7).toList(), plan!!.days.map { it.weekday })
    }

    @Test fun rejectsInvalid() {
        assertNull(WeeklyTrainingPlan.decode(payload(version = 2)))
        assertNull(WeeklyTrainingPlan.decode(payload((1..6).toList())))
        assertNull(WeeklyTrainingPlan.decode(payload(listOf(1, 2, 3, 4, 5, 6, 6))))
        assertNull(WeeklyTrainingPlan.decode(payload(listOf(0, 2, 3, 4, 5, 6, 7))))
        assertNull(WeeklyTrainingPlan.decode("not json"))
        assertNull(WeeklyTrainingPlan.decode("x".repeat(65537)))
        assertNull(WeeklyTrainingPlan.decode(null))
    }

    @Test fun emptySlotsAndNoteAreRest() {
        val plan = WeeklyTrainingPlan.decode(payload(morning = "", note = ""))!!
        assertTrue(plan.days.all { it.morning.isEmpty() })
        assertEquals("", plan.note)
    }

    @Test fun missingOrNonStringFieldsRejected() {
        assertTrue(invalid(payload(morning = null)))   // отсутствующий ключ — не отдых
        assertTrue(invalid(payload(morning = 5)))
        assertTrue(invalid(payload(title = "")))
        assertTrue(invalid(payload(title = "   ")))
        assertTrue(invalid(payload(title = null)))
        assertTrue(invalid(payload(note = null)))
    }

    @Test fun lengthLimits() {
        assertTrue(invalid(payload(title = "t".repeat(WeeklyTrainingPlan.MAX_TITLE + 1))))
        assertFalse(invalid(payload(title = "t".repeat(WeeklyTrainingPlan.MAX_TITLE))))
        assertTrue(invalid(payload(morning = "m".repeat(WeeklyTrainingPlan.MAX_SLOT + 1))))
        assertTrue(invalid(payload(note = "n".repeat(WeeklyTrainingPlan.MAX_NOTE + 1))))
    }

    @Test fun controlCharactersRejectedButNewlineAllowed() {
        assertTrue(invalid(payload(morning = "a\u0000b")))
        assertTrue(invalid(payload(morning = "a\tb")))
        assertFalse(invalid(payload(note = "line1\nline2")))
    }

    @Test fun nonIntegerWeekdayRejected() {
        val raw = payload().replace("\"weekday\":1", "\"weekday\":1.5")
        assertTrue(invalid(raw))
    }

    @Test fun encodeRoundTripAndDeterministic() {
        val plan = WeeklyTrainingPlan("Тест \"кавычки\" \\ слеш",
            (1..7).map { PlannedTrainingDay(it, "утро $it", if (it % 2 == 0) "" else "вечер") }, "a\nb")
        val encoded = plan.encode()
        assertEquals(plan, WeeklyTrainingPlan.decode(encoded))
        assertEquals(encoded, WeeklyTrainingPlan.decode(encoded)!!.encode())
        assertTrue(encoded.startsWith("{\"schemaVersion\":1,\"title\":"))
    }

    @Test fun blankIsValid() {
        val blank = WeeklyTrainingPlan.blank()
        assertEquals(blank, WeeklyTrainingPlan.decode(blank.encode()))
    }
}
