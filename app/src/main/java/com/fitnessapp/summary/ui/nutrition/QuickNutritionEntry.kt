package com.fitnessapp.summary.ui.nutrition

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.fitnessapp.summary.FitnessSummaryApp
import com.fitnessapp.summary.nutrition.NutritionMeal
import com.fitnessapp.summary.nutrition.NutritionPhoto
import com.fitnessapp.summary.nutrition.NutritionRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.time.LocalDateTime
import java.util.UUID

/** Быстрая фиксация еды не зависит от загрузки сводки и не требует перехода в дневник. */
@Composable
internal fun QuickNutritionEntry(app: FitnessSummaryApp) {
    val owner by app.nutritionRepository.owner.collectAsState()
    key(owner) { OwnerQuickNutritionEntry(app, owner) }
}

@Composable
private fun OwnerQuickNutritionEntry(app: FitnessSummaryApp, owner: String) {
    val repo = app.nutritionRepository
    // One stable ID per submitted entry, including camera return and activity recreation.
    var pendingId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingOwner by rememberSaveable { mutableStateOf<String?>(null) }
    var mode by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf("") }
    var time by rememberSaveable { mutableStateOf("") }
    var input by rememberSaveable { mutableStateOf("") }
    var ready by rememberSaveable { mutableStateOf(false) }
    var retry by rememberSaveable { mutableIntStateOf(0) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    var textDialog by rememberSaveable { mutableStateOf(false) }
    var text by rememberSaveable { mutableStateOf("") }
    var latestId by rememberSaveable { mutableStateOf<String?>(null) }
    var editorId by rememberSaveable { mutableStateOf<String?>(null) }

    fun clearPending() {
        pendingId = null; pendingOwner = null; mode = ""; date = ""; time = ""; input = ""; ready = false
    }
    fun begin(id: String, kind: String, value: String = "") {
        val now = LocalDateTime.now()
        pendingId = id; pendingOwner = owner; mode = kind
        date = now.toLocalDate().toString(); time = now.toLocalTime().withSecond(0).withNano(0).toString()
        input = value; error = null; notice = null; ready = kind == "text"
    }

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val id = pendingId
        if (id != null && mode == "photo" && pendingOwner == owner && repo.owner.value == owner) {
            if (success) ready = true
            else {
                runCatching { repo.photos.discardEmptyCapture(owner, id) }
                clearPending()
            }
        } else clearPending()
    }

    LaunchedEffect(pendingId, ready, retry) {
        val id = pendingId ?: return@LaunchedEffect
        if (!ready) return@LaunchedEffect
        if (pendingOwner != owner || repo.owner.value != owner) {
            clearPending()
            return@LaunchedEffect
        }
        try {
            // Never create a diary row before a successful photo or explicit text submission.
            // A repeat after recreation resumes the same ID rather than duplicating the meal.
            val existing = repo.getMeal(id)
            val saved = existing ?: repo.saveMeal(NutritionMeal(
                id = id, date = date, time = time, text = input,
                photos = if (mode == "photo") listOf(repo.photos.finishCapture(owner,
                    NutritionPhoto(id = id, archiveStatus = "local"))) else emptyList(),
                localOwnerId = owner
            ))
            check(repo.owner.value == owner) { "Аккаунт изменился" }
            latestId = saved.id
            error = null
            try {
                if (saved.recognitionState == "none" && saved.status == "draft") {
                    repo.requestRecognition(saved.id, expectedOwner = owner)
                }
                notice = if (repo.serverUrl.isBlank() || owner == NutritionRepository.LOCAL_OWNER)
                    "Запись сохранена. Распознавание ждёт подключения."
                else "Запись сохранена. Состав можно проверить позже."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                notice = "Запись сохранена. Откройте её, чтобы повторить распознавание."
            }
            clearPending()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            // Keep the original capture and submission ID for an explicit, safe retry.
            error = "Не удалось сохранить запись. Повторите попытку."
        }
    }

    val observed by remember(repo, owner, latestId) {
        val id = latestId
        if (id == null) flowOf<NutritionMeal?>(null)
        else repo.observeMeals().map { rows -> rows.firstOrNull { it.id == id && it.localOwnerId == owner } }.catch { emit(null) }
    }.collectAsState(initial = null)
    val latest = observed?.takeIf { it.id == latestId && it.localOwnerId == owner }
    val idle = pendingId == null && !textDialog && editorId == null

    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Button(onClick = {
            if (pendingId == null && !textDialog && editorId == null && repo.owner.value == owner) {
                try {
                    val capture = repo.photos.prepareCapture(owner)
                    begin(capture.photo.id, "photo")
                    camera.launch(capture.uri)
                } catch (_: Exception) {
                    pendingId?.let { runCatching { repo.photos.discardEmptyCapture(owner, it) } }
                    clearPending(); error = "Не удалось открыть камеру. Можно записать еду текстом."
                }
            }
        }, enabled = idle, modifier = Modifier.fillMaxWidth().testTag("quick-food-camera")) {
            Icon(Icons.Filled.PhotoCamera, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Сфотографировать еду")
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { text = ""; textDialog = true; error = null }, enabled = idle,
                modifier = Modifier.testTag("quick-food-text")) { Text("Записать текстом") }
            if (latest != null) TextButton(onClick = { editorId = latest.id }, enabled = idle,
                modifier = Modifier.testTag("quick-food-open")) { Text("Открыть запись") }
        }
        if (pendingId != null && ready && error == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Сохраняем запись…", style = MaterialTheme.typography.bodySmall)
        } else if (error != null) {
            Text(error.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            if (pendingId != null && ready) TextButton(onClick = { error = null; retry++ }) { Text("Повторить сохранение") }
        } else {
            Text(notice ?: "Питание сегодня · состав подтвердите позже", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (textDialog) {
        val focus = remember { FocusRequester() }
        AlertDialog(onDismissRequest = { textDialog = false; text = "" },
            title = { Text("Что съели?") },
            text = {
                OutlinedTextField(text, { text = it.take(12000) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("quick-food-input"),
                    label = { Text("Что и сколько съедено") }, placeholder = { Text("Например, творог 150 г") }, minLines = 2)
                LaunchedEffect(Unit) { focus.requestFocus() }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (pendingId == null && repo.owner.value == owner && text.isNotBlank()) {
                        begin(UUID.randomUUID().toString(), "text", text.trim())
                        textDialog = false; text = ""
                    }
                }, enabled = text.isNotBlank()) { Text("Сохранить и распознать") }
            },
            dismissButton = { TextButton(onClick = { textDialog = false; text = "" }) { Text("Отмена") } }
        )
    }
    latest?.takeIf { it.id == editorId }?.let { meal ->
        NutritionMealEditor(app, owner, meal, onClose = { editorId = null })
    }
}
