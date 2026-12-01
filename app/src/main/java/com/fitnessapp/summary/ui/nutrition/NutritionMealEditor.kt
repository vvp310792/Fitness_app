package com.fitnessapp.summary.ui.nutrition

import android.Manifest
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fitnessapp.summary.FitnessSummaryApp
import com.fitnessapp.summary.nutrition.*
import com.fitnessapp.summary.ui.components.ConfirmAction
import com.fitnessapp.summary.ui.components.ExpandableSection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NutritionMealEditor(app: FitnessSummaryApp, owner: String, initial: NutritionMeal, onClose: () -> Unit) {
    val repo = app.nutritionRepository
    var json by rememberSaveable(initial.id) { mutableStateOf(NutritionJson.meal(initial).toString()) }
    var version by rememberSaveable(initial.id) { mutableLongStateOf(initial.localVersion) }
    var dirty by rememberSaveable(initial.id) { mutableStateOf(false) }
    var dateInput by rememberSaveable(initial.id) { mutableStateOf(initial.date) }
    var timeInput by rememberSaveable(initial.id) { mutableStateOf(initial.time) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var closePrompt by remember { mutableStateOf(false) }
    var reloadPrompt by remember { mutableStateOf(false) }
    var itemEditor by rememberSaveable { mutableStateOf<String?>(null) }
    var portionId by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf(false) }
    var supplementFromReferenceId by rememberSaveable { mutableStateOf<String?>(null) }
    var wholePortion by rememberSaveable { mutableStateOf(false) }
    var captureId by rememberSaveable { mutableStateOf<String?>(null) }
    var captureOwner by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val meal = remember(json, version, owner) { NutritionJson.meal(JSONObject(json), initial.id).copy(localVersion = version, localOwnerId = owner) }
    fun change(value: NutritionMeal) { json = NutritionJson.meal(value.copy(status = "draft")).toString(); dirty = true }
    fun candidate() = meal.copy(date = dateInput, time = timeInput)
    fun accept(value: NutritionMeal) { json = NutritionJson.meal(value).toString(); version = value.localVersion; dateInput = value.date; timeInput = value.time; dirty = false }
    fun close() { if (dirty) closePrompt = true else onClose() }
    fun perform(action: suspend () -> Unit) { scope.launch {
        busy = true; error = null
        try { check(repo.owner.value == owner) { "Аккаунт изменился" }; action() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Действие не завершено. Ваши изменения остались в редакторе." }
        finally { busy = false }
    } }
    val childOpen = itemEditor != null || portionId != null || search || supplementFromReferenceId != null || wholePortion || captureId != null
    LaunchedEffect(initial.localVersion, initial.recognitionState, initial.photos) { if (!dirty && !busy && !childOpen) accept(initial) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) perform {
            val imported = uris.take((4 - meal.photos.size).coerceAtLeast(0)).map { repo.importPhoto(it) }
            change(meal.copy(photos = (meal.photos + imported).distinctBy { it.sha256 }))
        }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val id = captureId
        val captured = captureOwner
        captureId = null; captureOwner = null
        if (saved && id != null && captured == owner) perform {
            val photo = repo.photos.finishCapture(owner, NutritionPhoto(id = id, archiveStatus = "local"))
            change(meal.copy(photos = (meal.photos + photo).distinctBy { it.sha256 }.take(4)))
        }
    }
    Dialog(onDismissRequest = { if (!busy) close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(topBar = { TopAppBar(title = { Text(if (meal.status == "confirmed") "Запись о питании" else "Черновик питания") },
                navigationIcon = { IconButton(onClick = { close() }, enabled = !busy) { Icon(Icons.Default.Close, "Закрыть редактор") } }) }) { padding ->
                LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding().testTag("nutrition-meal-editor"), contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    item {
                        OutlinedTextField(meal.title, { change(meal.copy(title = it.take(300))) }, modifier = Modifier.fillMaxWidth(), label = { Text("Название") }, singleLine = true)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(dateInput, { dateInput = it; dirty = true }, modifier = Modifier.weight(1f), label = { Text("Дата ГГГГ-ММ-ДД") }, singleLine = true)
                            OutlinedTextField(timeInput, { timeInput = it; dirty = true }, modifier = Modifier.weight(1f), label = { Text("Время ЧЧ:ММ") }, singleLine = true)
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(meal.text, { change(meal.copy(text = it.take(12000))) }, modifier = Modifier.fillMaxWidth(), label = { Text("Что и сколько съедено") },
                            placeholder = { Text("Название блюда, ингредиенты, масса или объём. Для фото карточки укажите, сколько съели.") }, minLines = 3)
                        Text("Несколько фотографий относятся к одному приёму пищи. Фото блюда и карточки помогают уточнить одну запись.", style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                try {
                                    val capture = repo.photos.prepareCapture(owner)
                                    captureId = capture.photo.id; captureOwner = owner
                                    camera.launch(capture.uri)
                                } catch (e: Exception) { error = e.message ?: "Не удалось открыть камеру" }
                            }, enabled = !busy && meal.photos.size < 4) { Text("Снять фото") }
                            OutlinedButton(onClick = { picker.launch("image/*") }, enabled = !busy && meal.photos.size < 4) { Text("Из галереи") }
                        }
                    }
                    items(meal.photos, key = { "photo:${it.id}" }) { photo ->
                        NutritionCard {
                            NutritionPhotoPreview(repo, owner, photo)
                            Text(when (photo.archiveStatus) {
                                "archived" -> "Архив подтверждён: ${photo.archivePath.orEmpty()}"
                                "failed" -> "Архив пока недоступен. Оригинал сохраняется на телефоне."
                                else -> "Оригинал на телефоне · ожидает архивирования"
                            }, style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { change(meal.copy(photos = meal.photos.filterNot { it.id == photo.id })) }, enabled = !busy) { Text("Убрать из записи") }
                        }
                    }
                    item {
                        Button(onClick = { perform {
                            val saved = repo.saveMeal(candidate().copy(status = "draft"))
                            accept(saved)
                            repo.requestRecognition(saved.id, expectedOwner = owner)
                            repo.getMeal(saved.id)?.let(::accept)
                            if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } }, enabled = !busy && (meal.text.isNotBlank() || meal.photos.isNotEmpty()), modifier = Modifier.fillMaxWidth()) { Text("Распознать и предложить состав") }
                        Text("Gemma на bioinfo оценивает блюдо и порцию; численные значения состава берутся из справочников или прочитанной этикетки. Перед итогами вы подтверждаете результат.", style = MaterialTheme.typography.bodySmall)
                        if (initial.recognitionState != "none") {
                            Text(recognitionLabel(initial), style = MaterialTheme.typography.titleSmall)
                            if (initial.recognitionMessage.isNotBlank()) Text(initial.recognitionMessage, style = MaterialTheme.typography.bodySmall)
                        }
                        if (initial.recognitionState == "review") TextButton(onClick = { reloadPrompt = true }, enabled = !busy) { Text("Заменить состав результатом распознавания") }
                        if (initial.localVersion != version && dirty) Text("Запись обновилась в фоне. Ваши правки сохранены в редакторе. Сначала проверьте новую версию.", color = MaterialTheme.colorScheme.error)
                    }
                    item {
                        Text("Состав и порции", style = MaterialTheme.typography.titleLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { search = true }, enabled = !busy && meal.items.size < 100) { Text("Из справочника") }
                            OutlinedButton(onClick = { itemEditor = "new:" + UUID.randomUUID() }, enabled = !busy && meal.items.size < 100) { Text("Вручную / БАД") }
                        }
                        if (meal.items.any { it.sourceType == "food" }) TextButton(onClick = { wholePortion = true }, enabled = !busy) {
                            Text("Съеденная доля блюда")
                        }
                    }
                    items(meal.items, key = { it.id }) { item ->
                        NutritionCard {
                            Text(item.name, style = MaterialTheme.typography.titleMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { portionId = item.id }, enabled = !busy) { Text("${nf(item.quantity)} ${nu(item.basisUnit)} · изменить") }
                                if (item.sourceType == "supplement") AssistChip(onClick = {}, label = { Text("БАД") })
                            }
                            if (item.quantity <= 0) Text("Уточните количество перед подтверждением", color = MaterialTheme.colorScheme.error)
                            if (item.estimated || item.nutrients.any { it.estimated }) Text("Порция или состав оценены", style = MaterialTheme.typography.bodySmall)
                            val e = NutritionAnalytics.totals(listOf(item)).firstOrNull { it.id == "energy_kcal" }
                            Text("${amount(e)} ккал в указанной порции", style = MaterialTheme.typography.bodyMedium)
                            if (item.notes.isNotBlank()) Text(item.notes, style = MaterialTheme.typography.bodySmall)
                            Row {
                                TextButton(onClick = { itemEditor = NutritionJson.item(item).toString() }, enabled = !busy) { Text("Состав и источник") }
                                TextButton(onClick = { change(meal.copy(items = meal.items.filterNot { it.id == item.id })) }, enabled = !busy) { Text("Убрать") }
                            }
                            if (item.sourceType == "food") TextButton(onClick = { supplementFromReferenceId = item.id }, enabled = !busy) {
                                Text("Дополнить из справочника")
                            }
                        }
                    }
                    item {
                        val totals = NutritionAnalytics.totals(meal.items)
                        if (meal.items.isNotEmpty()) ExpandableSection("Все нутриенты записи", "КБЖУ, клетчатка и доступный состав") {
                            totals.forEach { n -> Text("${n.name}: ${amount(n)} ${nu(n.unit)} · ${n.knownItems}/${n.totalItems} позиций", style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                    item {
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        Button(onClick = { perform {
                            require(!LocalDate.parse(dateInput).isAfter(LocalDate.now())) { "Съеденную пищу нельзя записать на будущую дату" }
                            accept(repo.saveMeal(candidate().copy(status = "confirmed"))); onClose()
                        } }, enabled = !busy && meal.items.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text("Подтвердить состав и сохранить") }
                        OutlinedButton(onClick = { perform { accept(repo.saveMeal(candidate().copy(status = "draft"))); onClose() } },
                            enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Сохранить черновик") }
                        Text("Только подтверждённая запись входит в дневные итоги. Исправления сохраняются для следующих похожих блюд.", style = MaterialTheme.typography.bodySmall)
                        if (initial.localVersion != version) TextButton(onClick = { reloadPrompt = true }, enabled = !busy) { Text("Загрузить актуальную версию") }
                        ConfirmAction("Удалить запись", "Удалить приём пищи?", "Запись исчезнет из итогов на всех синхронизированных устройствах. Сохранённые блюда и фото в архиве останутся.", enabled = !busy) {
                            perform { repo.deleteMeal(meal.id); onClose() }
                        }
                    }
                }
            }
        }
    }
    itemEditor?.let { encoded ->
        val item = remember(encoded) { if (encoded.startsWith("new:")) NutritionItem(id = encoded.removePrefix("new:")) else NutritionJson.item(JSONObject(encoded)) }
        NutritionItemEditor(item, onClose = { itemEditor = null }, onSave = { item ->
            change(meal.copy(items = if (meal.items.any { it.id == item.id }) meal.items.map { if (it.id == item.id) item else it } else meal.items + item))
            itemEditor = null
        })
    }
    portionId?.let { id ->
        meal.items.firstOrNull { it.id == id }?.let { item ->
            PortionDialog(item, onClose = { portionId = null }, onSave = { quantity, estimated ->
                change(meal.copy(items = meal.items.map { if (it.id == id) it.copy(quantity = quantity, estimated = estimated) else it })); portionId = null
            })
        }
    }
    if (wholePortion) WholePortionDialog(onClose = { wholePortion = false }, onSave = { percent ->
        val updated = NutritionComposition.scaleFoodPortion(meal.items, percent)
        change(meal.copy(items = updated))
        wholePortion = false
    })
    if (search) FoodSearchDialog(repo, onClose = { search = false }, onSelect = { food ->
        itemEditor = NutritionJson.item(food.toItem(food.basisQuantity)).toString(); search = false
    })
    supplementFromReferenceId?.let { id ->
        meal.items.firstOrNull { it.id == id }?.let { current ->
            FoodSearchDialog(repo, onClose = { supplementFromReferenceId = null }, onSelect = { food ->
                val completed = NutritionComposition.completeFromReference(current, food)
                itemEditor = NutritionJson.item(completed).toString()
                supplementFromReferenceId = null
            }, contextHint = "Выберите тот же продукт и способ приготовления для «${current.name}». Известные значения останутся; недостающий состав будет добавлен как оценка. Проверьте результат перед сохранением.")
        }
    }
    if (closePrompt) AlertDialog(onDismissRequest = { closePrompt = false }, title = { Text("Сохранить изменения?") },
        text = { Text("В редакторе есть изменения. Можно сохранить их черновиком и вернуться позже.") },
        confirmButton = { TextButton(onClick = { closePrompt = false; perform { accept(repo.saveMeal(candidate().copy(status = "draft"))); onClose() } }) { Text("Сохранить черновик") } },
        dismissButton = { Row {
            TextButton(onClick = { closePrompt = false }) { Text("Продолжить") }
            TextButton(onClick = { closePrompt = false; onClose() }) { Text("Не сохранять") }
        } })
    if (reloadPrompt) AlertDialog(onDismissRequest = { reloadPrompt = false }, title = { Text("Заменить состав редактора?") },
        text = { Text("Несохранённые правки в редакторе будут заменены. Если есть новый результат распознавания, он останется черновиком для проверки.") },
        confirmButton = { TextButton(onClick = { reloadPrompt = false; perform {
            if (initial.recognitionState == "review") repo.applyRecognitionResult(meal.id)
            repo.getMeal(meal.id)?.let(::accept)
        } }) { Text("Загрузить") } }, dismissButton = { TextButton(onClick = { reloadPrompt = false }) { Text("Отмена") } })
}

@Composable
private fun WholePortionDialog(onClose: () -> Unit, onSave: (Double) -> Unit) {
    var percent by rememberSaveable { mutableStateOf("100") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onClose, title = { Text("Съеденная доля блюда") }, text = { Column {
        Text("Укажите процент от текущих количеств еды: например, 50 — половина. Количество БАД учитывается отдельно.")
        NumberField("Съедено, %", percent, { percent = it })
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    } }, confirmButton = { TextButton(onClick = {
        try { onSave(requiredNumber(percent)) }
        catch (e: IllegalArgumentException) { error = e.message ?: "Проверьте долю и исходные количества" }
    }) { Text("Применить ко всей еде") } }, dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } })
}

@Composable
private fun PortionDialog(item: NutritionItem, onClose: () -> Unit, onSave: (Double, Boolean) -> Unit) {
    var quantity by rememberSaveable(item.id) { mutableStateOf(inputNumber(item.quantity)) }
    var estimated by rememberSaveable(item.id) { mutableStateOf(item.estimated) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onClose, title = { Text(item.name) }, text = { Column {
        NumberField("Съедено, ${nu(item.basisUnit)}", quantity, { quantity = it })
        Row { Checkbox(estimated, { estimated = it }); Text("Количество оценено") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    } }, confirmButton = { TextButton(onClick = {
        try { val q = requiredNumber(quantity); require(q > 0 && q <= 100000) { "Укажите количество больше нуля" }; onSave(q, estimated) }
        catch (e: IllegalArgumentException) { error = e.message }
    }) { Text("Применить") } }, dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } })
}

@Composable
internal fun FoodSearchDialog(repo: NutritionRepository, onClose: () -> Unit, onSelect: (FoodReference) -> Unit, contextHint: String? = null) {
    var query by rememberSaveable { mutableStateOf("") }
    var foods by remember { mutableStateOf<List<FoodReference>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = onClose, title = { Text("Поиск в справочнике") }, text = {
        LazyColumn(Modifier.heightIn(max = 550.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            contextHint?.let { hint -> item { Text(hint, style = MaterialTheme.typography.bodySmall) } }
            item { OutlinedTextField(query, { query = it.take(200) }, label = { Text("Продукт или название") }, singleLine = true) }
            item { Button(onClick = { scope.launch {
                busy = true; error = null
                try { foods = repo.searchFoods(query); searched = true }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e.message ?: "Поиск недоступен" }
                finally { busy = false }
            } }, enabled = query.isNotBlank() && !busy) { Text(if (busy) "Ищем…" else "Найти") } }
            item { Text("Без сети доступны ранее найденные продукты. USDA содержит английские названия; распознавание может перевести запрос.", style = MaterialTheme.typography.bodySmall) }
            error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
            if (searched && foods.isEmpty()) item { Text("Совпадений нет. Попробуйте другое название или добавьте данные этикетки вручную.") }
                items(foods, key = { it.id }) { food ->
                    TextButton(onClick = {
                        try { onSelect(food) }
                        catch (e: IllegalArgumentException) { error = e.message ?: "Не удалось совместить основания и единицы состава" }
                    }, modifier = Modifier.fillMaxWidth()) {
                        Column { Text(food.name); Text("${food.source} · ${food.sourceVersion} · на ${nf(food.basisQuantity)} ${nu(food.basisUnit)}", style = MaterialTheme.typography.bodySmall) }
                    }
                }
        }
    }, confirmButton = { TextButton(onClick = onClose) { Text("Закрыть") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NutritionItemEditor(initial: NutritionItem, onClose: () -> Unit, onSave: (NutritionItem) -> Unit, quantityLabel: String = "Съеденное количество") {
    var name by rememberSaveable(initial.id) { mutableStateOf(initial.name) }
    var quantity by rememberSaveable(initial.id) { mutableStateOf(inputNumber(initial.quantity)) }
    var basis by rememberSaveable(initial.id) { mutableStateOf(inputNumber(initial.basisQuantity)) }
    var unit by rememberSaveable(initial.id) { mutableStateOf(initial.basisUnit) }
    var kind by rememberSaveable(initial.id) { mutableStateOf(initial.sourceType) }
    var estimated by rememberSaveable(initial.id) { mutableStateOf(initial.estimated) }
    var notes by rememberSaveable(initial.id) { mutableStateOf(initial.notes) }
    var nutrientsJson by rememberSaveable(initial.id) { mutableStateOf(NutritionJson.array(initial.nutrients.map(NutritionJson::nutrient)).toString()) }
    var nutrientId by rememberSaveable { mutableStateOf("energy_kcal") }
    var value by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val nutrients = remember(nutrientsJson) { NutritionJson.objects(org.json.JSONArray(nutrientsJson)).map(NutritionJson::nutrient) }
    val uriHandler = LocalUriHandler.current
    val choices = (NutritionReferences.definitions.map { it.id to it.name } + nutrients.map { it.id to it.name }).distinctBy { it.first }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(topBar = { TopAppBar(title = { Text("Продукт и состав") }, navigationIcon = {
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Закрыть продукт") }
            }) }) { padding ->
                Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(name, { name = it.take(500) }, label = { Text("Название продукта или БАД") }, modifier = Modifier.fillMaxWidth())
                    NumberField(quantityLabel, quantity, { quantity = it })
                    ChoiceField("Единица количества", unit, listOf("g" to "Граммы", "ml" to "Миллилитры", "unit" to "Штуки / порции")) { unit = it }
                    ChoiceField("Источник потребления", kind, listOf("food" to "Еда", "supplement" to "БАД")) { kind = it }
                    Row { Checkbox(estimated, { estimated = it }); Text("Порция или состав оценены") }
                    NumberField("Состав указан на количество", basis, { basis = it }, "Например, 100 г или 1 таблетка; единица та же, что выше")
                    Text("Все значения ниже относятся к этой основе. Изменяйте основу и единицу только по этикетке: приложение не угадывает плотность и массу таблетки.", style = MaterialTheme.typography.bodySmall)
                    if (initial.nutrients.isNotEmpty()) TextButton(onClick = { nutrientsJson = "[]" }) { Text("Очистить состав для ввода с другой основой") }
                    OutlinedTextField(notes, { notes = it.take(6000) }, label = { Text("Примечание / текст этикетки") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    Text("Значения из источника", style = MaterialTheme.typography.titleMedium)
                    if (nutrients.isEmpty()) Text("Состав пока неизвестен. Внесите значения с этикетки или выберите продукт из справочника.")
                    nutrients.forEach { n ->
                        OutlinedCard(Modifier.fillMaxWidth().clickable { nutrientId = n.id; value = n.amount?.let(::inputNumber).orEmpty() }) {
                            Column(Modifier.padding(10.dp)) {
                                Text("${NutritionReferences.find(n.id)?.name ?: n.name}: ${n.amount?.let(::nf) ?: "нет данных"} ${nu(n.unit)}")
                                Text("${n.source.ifBlank { "Источник не указан" }} ${n.sourceVersion}" + if (n.estimated) " · оценка" else "", style = MaterialTheme.typography.bodySmall)
                                if (n.sourceUrl.startsWith("https://")) TextButton(onClick = { uriHandler.openUri(n.sourceUrl) }) { Text("Источник") }
                            }
                        }
                    }
                    HorizontalDivider()
                    Text("Добавить или исправить значение", style = MaterialTheme.typography.titleMedium)
                    ChoiceField("Нутриент", nutrientId, choices) { id -> nutrientId = id; value = nutrients.firstOrNull { it.id == id }?.amount?.let(::inputNumber).orEmpty() }
                    val definition = NutritionReferences.find(nutrientId)
                    val existing = nutrients.firstOrNull { it.id == nutrientId }
                    val nutrientUnit = definition?.unit ?: existing?.unit.orEmpty()
                    NumberField("На указанную основу, ${nu(nutrientUnit)}", value, { value = it }, "Пусто — неизвестно. 0 — подтверждённый ноль.")
                    Button(onClick = {
                        try {
                            val amount = optionalNumber(value)
                            val n = NutrientValue(nutrientId, definition?.name ?: existing?.name ?: nutrientId, nutrientUnit, amount,
                                source = "user", sourceVersion = "Исправлено вручную ${LocalDate.now()}", estimated = estimated)
                            val updated = (nutrients.filterNot { it.id == nutrientId } + n).sortedBy { NutritionReferences.order(it.id) }
                            NutritionValidation.item(initial.copy(name = name.ifBlank { "Черновик" }, nutrients = updated), requirePositive = false)
                            nutrientsJson = NutritionJson.array(updated.map(NutritionJson::nutrient)).toString(); error = null
                        } catch (e: IllegalArgumentException) { error = e.message }
                    }) { Text("Применить значение") }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Button(onClick = {
                        try {
                            val basisNumber = requiredNumber(basis)
                            val basisChanged = basisNumber != initial.basisQuantity || unit != initial.basisUnit
                            require(!basisChanged || nutrients.all { it.source == "user" }) {
                                "При смене основы очистите состав и введите значения для новой основы. Пересчёт г в мл или таблетки без массы невозможен."
                            }
                            val result = initial.copy(name = name.trim(), quantity = requiredNumber(quantity), basisQuantity = basisNumber, basisUnit = unit,
                                sourceType = kind, estimated = estimated, notes = notes, nutrients = nutrients, foodId = if (basisChanged) null else initial.foodId)
                            NutritionValidation.item(result); onSave(result)
                        } catch (e: Exception) { error = e.message ?: "Проверьте данные продукта" }
                    }, modifier = Modifier.fillMaxWidth()) { Text("Сохранить продукт") }
                }
            }
        }
    }
}

@Composable
private fun NutritionPhotoPreview(repo: NutritionRepository, owner: String, photo: NutritionPhoto) {
    var expanded by remember { mutableStateOf(false) }
    val preview by produceState<ImageBitmap?>(null, owner, photo.id, photo.sha256) {
        value = withContext(Dispatchers.IO) {
            try {
                if (!repo.photos.exists(owner, photo)) null else {
                    val data = repo.photos.recognitionImage(owner, photo).getString("data")
                    val bytes = Base64.decode(data, Base64.NO_WRAP)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        }
    }
    val bitmap = preview
    if (bitmap == null) Text(if (repo.photos.exists(owner, photo)) "Загружаем фотографию…" else "Оригинал на другом устройстве или в архиве", style = MaterialTheme.typography.bodySmall)
    else Image(bitmap, "Фотография еды или этикетки", Modifier.fillMaxWidth().height(180.dp).clickable { expanded = true }, contentScale = ContentScale.Fit)
    if (expanded && bitmap != null) Dialog(onDismissRequest = { expanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) { Column(Modifier.fillMaxSize().padding(16.dp)) {
            TextButton(onClick = { expanded = false }) { Text("Закрыть фотографию") }
            Image(bitmap, "Фотография еды или этикетки", Modifier.fillMaxWidth().weight(1f), contentScale = ContentScale.Fit)
        } }
    }
}
