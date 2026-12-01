package com.fitnessapp.summary.plan

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * План — намерение, а не факт: он не должен попасть ни в Room, ни в зеркало, ни в метрики
 * архива. Проверяется по исходникам, потому что нарушение выглядит как обычный импорт DAO,
 * и ни один поведенческий тест плана его не заметит.
 */
class PlanIsolationTest {
    private fun source(rel: String): File {
        val candidates = listOf(File("src/main/java/$rel"), File("app/src/main/java/$rel"))
        return candidates.firstOrNull { it.exists() } ?: error("не найден $rel")
    }

    private val planFiles: List<File>
        get() {
            val dir = source("com/fitnessapp/summary/plan")
            val files = dir.listFiles { f -> f.extension == "kt" }!!.toList() +
                source("com/fitnessapp/summary/analytics/WeeklyTrainingPlan.kt")
            assertTrue(files.size >= 6)
            return files
        }

    @Test fun planCodeDoesNotTouchRoomOrMirror() {
        val forbidden = listOf("androidx.room", "AppDatabase", "Dao", "CloudMirror", "MirrorLayout", "WorkoutRepository", "SummaryRepository")
        for (f in planFiles) {
            val text = f.readText()
            for (word in forbidden) assertFalse("${f.name} упоминает $word", text.contains(word))
        }
    }

    @Test fun archiveAnalyticsDoNotReadPlan() {
        val dir = source("com/fitnessapp/summary/analytics")
        val readers = dir.listFiles { f -> f.extension == "kt" && f.name != "WeeklyTrainingPlan.kt" }!!
            .filter { it.readText().contains("WeeklyTrainingPlan") || it.readText().contains("TrainingPlanRepository") }
            .map { it.name }
        assertEquals(emptyList<String>(), readers)
    }
}
