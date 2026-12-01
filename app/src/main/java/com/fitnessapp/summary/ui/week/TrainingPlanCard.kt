package com.fitnessapp.summary.ui.week

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fitnessapp.summary.FitnessSummaryApp
import com.fitnessapp.summary.analytics.PlannedTrainingDay
import com.fitnessapp.summary.analytics.WeeklyTrainingPlan
import com.fitnessapp.summary.plan.PlanScope
import com.fitnessapp.summary.plan.LocalPlanState
import com.fitnessapp.summary.plan.TrainingPlanRepository
import com.fitnessapp.summary.plan.PlanView
import com.fitnessapp.summary.sync.FirebaseSetup
import com.fitnessapp.summary.ui.components.InfoCard
import java.io.ByteArrayOutputStream
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val planDayLabels = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")

// FlowRow всё ещё помечен экспериментальным, как на «Трендах» и в «Я».
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TrainingPlanCard(app: FitnessSummaryApp) {
    val repo = app.trainingPlan
    val view by repo.view.collectAsState()
    key(view.scope) {
        TrainingPlanCardContent(app, repo, view)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrainingPlanCardContent(app: FitnessSummaryApp, repo: TrainingPlanRepository, view: PlanView) {
    var editBase by remember { mutableStateOf<LocalPlanState?>(null) }
    val editing = editBase != null
    var importBase by remember { mutableStateOf<LocalPlanState?>(null) }
    val owner = view.scope
    var importError by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val base = importBase
        importBase = null
        if (uri != null && base != null && !importing) {
            importing = true
            importError = null
            scope.launch {
                val raw = withContext(Dispatchers.IO) { readCapped(app, uri) }
                importError = if (raw == null) "Файл не прочитан или больше 64 КБ. Прежний план сохранён."
                else repo.importJson(raw, owner, base)?.let { "Не импортирован: $it. Прежний план сохранён." }
                importing = false
            }
        }
    }

    InfoCard("План тренировок") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            StatusLine(view)
            val plan = view.state.plan
            val conflict = view.state.conflict
            when {
                editing -> PlanEditor(
                    initial = editBase?.plan ?: WeeklyTrainingPlan.blank(),
                    onSave = { edited -> repo.save(edited, owner, editBase).also { if (it == null) editBase = null } },
                    onCancel = { editBase = null },
                )
                plan == null -> Text(
                    "Плана пока нет. Создайте его здесь или импортируйте JSON-файл. План хранится отдельно " +
                        "от истории занятий и не влияет на статистику.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                else -> PlanBody(plan)
            }

            if (conflict != null && !editing) {
                Text(
                    "План изменился в другом месте (версия ${conflict.revision}, ${byLabel(conflict.updatedBy)}). " +
                        "Выберите, какой оставить — другой будет заменён.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text("В облаке: ${conflict.plan.title}", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Button(enabled = !view.syncing, onClick = {
                        repo.keepMine(owner)
                    }) { Text("Оставить мой") }
                    OutlinedButton(enabled = !view.syncing, onClick = { repo.takeTheirs(owner) }) { Text("Взять из облака") }
                }
            }

            importError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

            if (!editing) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = { importError = null; editBase = view.state }) {
                        Text(if (plan == null) "Создать план" else "Изменить")
                    }
                    OutlinedButton(enabled = !importing, onClick = {
                        importBase = view.state
                        launcher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                    }) { Text(if (importing) "Импорт…" else "Импорт из файла") }
                    if (view.scope is PlanScope.Owner) {
                        Button(enabled = !view.syncing && conflict == null, onClick = {
                            repo.requestSync()
                        }) { Text(if (view.syncing) "Синхронизация…" else "Синхронизировать") }
                    }
                    if (view.localPlanWaiting) {
                        TextButton(onClick = { importError = repo.adoptLocalIntoAccount(owner) }) {
                            Text("Перенести план с телефона в аккаунт")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusLine(view: PlanView) {
    val s = view.state
    val where = when (view.scope) {
        PlanScope.Local -> if (FirebaseSetup.isConfigured) "Только на этом телефоне — войдите, чтобы синхронизировать"
        else "Только на этом телефоне"
        is PlanScope.Owner -> buildString {
            append("В аккаунте")
            if (s.baseRevision > 0) append(" · версия ").append(s.baseRevision)
            if (s.dirty) append(" · есть неотправленные изменения")
            if (s.lastSyncedAtMillis > 0) append(" · синхронизировано ")
                .append(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.lastSyncedAtMillis)))
        }
    }
    Text(where, style = MaterialTheme.typography.labelMedium)
    val note = view.message ?: s.lastError
    if (note != null) {
        val isError = view.message == null || note == s.lastError
        Text(
            note,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PlanBody(plan: WeeklyTrainingPlan) {
    Text(plan.title, style = MaterialTheme.typography.titleSmall)
    plan.days.forEach { day ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(planDayLabels[day.weekday - 1], style = MaterialTheme.typography.titleSmall)
            Column(Modifier.weight(1f)) {
                // Пустой слот — осознанный отдых, а не пропавшее поле: так и пишем.
                Text("Утро: ${day.morning.ifEmpty { "—" }}", style = MaterialTheme.typography.bodyMedium)
                Text("Вечер: ${day.evening.ifEmpty { "—" }}", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (plan.note.isNotEmpty()) Text(plan.note, style = MaterialTheme.typography.bodySmall)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlanEditor(initial: WeeklyTrainingPlan, onSave: (WeeklyTrainingPlan) -> String?, onCancel: () -> Unit) {
    var title by remember(initial) { mutableStateOf(initial.title) }
    var note by remember(initial) { mutableStateOf(initial.note) }
    val morning = remember(initial) { mutableStateListOf(*initial.days.map { it.morning }.toTypedArray()) }
    val evening = remember(initial) { mutableStateListOf(*initial.days.map { it.evening }.toTypedArray()) }
    var error by remember { mutableStateOf<String?>(null) }

    OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Название") }, singleLine = true)
    for (i in 0 until 7) {
        Text(planDayLabels[i], style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(morning[i], { morning[i] = it }, Modifier.fillMaxWidth(), label = { Text("Утро") })
        OutlinedTextField(evening[i], { evening[i] = it }, Modifier.fillMaxWidth(), label = { Text("Вечер") })
    }
    OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("Заметка") }, minLines = 2)
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Button(onClick = {
            val plan = WeeklyTrainingPlan(title, (1..7).map { PlannedTrainingDay(it, morning[it - 1], evening[it - 1]) }, note)
            error = onSave(plan)
        }) { Text("Сохранить") }
        OutlinedButton(onClick = onCancel) { Text("Отмена") }
    }
}

private fun byLabel(by: String) = when (by) {
    "pc" -> "изменено с компьютера"
    "app" -> "изменено в приложении"
    else -> "источник неизвестен"
}

/** Читает не больше лимита плана: огромный файл не должен целиком лечь в память. */
private fun readCapped(app: FitnessSummaryApp, uri: android.net.Uri): String? = try {
    app.contentResolver.openInputStream(uri)?.use { stream ->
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
} catch (_: Exception) {
    null
}
