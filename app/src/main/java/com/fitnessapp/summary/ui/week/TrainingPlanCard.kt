package com.fitnessapp.summary.ui.week

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fitnessapp.summary.FitnessSummaryApp
import com.fitnessapp.summary.analytics.WeeklyTrainingPlan
import com.fitnessapp.summary.ui.components.InfoCard
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val planDayLabels = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")

@Composable
fun TrainingPlanCard(app: FitnessSummaryApp) {
    val prefs = remember(app) { app.getSharedPreferences("weekly_training_plan", Context.MODE_PRIVATE) }
    var plan by remember(prefs) { mutableStateOf(WeeklyTrainingPlan.decode(prefs.getString("current", null))) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) {
            busy = true
            failed = false
            scope.launch {
                val imported = withContext(Dispatchers.IO) {
                    try {
                        val raw = app.contentResolver.openInputStream(uri)?.use { stream ->
                            val buffer = ByteArray(4096)
                            val result = ByteArrayOutputStream()
                            while (true) {
                                val count = stream.read(buffer)
                                if (count < 0) break
                                if (result.size() + count > WeeklyTrainingPlan.MAX_BYTES) return@use null
                                result.write(buffer, 0, count)
                            }
                            result.toString("UTF-8")
                        }
                        val decoded = WeeklyTrainingPlan.decode(raw)
                        if (decoded != null && prefs.edit().putString("current", raw).commit()) decoded else null
                    } catch (_: Exception) { null }
                }
                if (imported != null) plan = imported else failed = true
                busy = false
            }
        }
    }
    InfoCard("План тренировок") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val current = plan
            if (current == null) {
                Text("Импортируйте недельный план из JSON-файла. План хранится на этом устройстве отдельно от истории занятий.")
            } else {
                Text(current.title, style = MaterialTheme.typography.titleSmall)
                Text("Запланированные занятия", style = MaterialTheme.typography.labelMedium)
                current.days.forEach { day ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(planDayLabels[day.weekday - 1], style = MaterialTheme.typography.titleSmall)
                        Column(Modifier.weight(1f)) {
                            Text("Утро: ${day.morning}", style = MaterialTheme.typography.bodyMedium)
                            Text("Вечер: ${day.evening}", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                Text(current.note, style = MaterialTheme.typography.bodySmall)
            }
            if (failed) Text("Не удалось импортировать план. Предыдущий план сохранён.", color = MaterialTheme.colorScheme.error)
            OutlinedButton(enabled = !busy, onClick = { launcher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) {
                Text(if (busy) "Импорт…" else if (current == null) "Импортировать план" else "Заменить план")
            }
        }
    }
}
