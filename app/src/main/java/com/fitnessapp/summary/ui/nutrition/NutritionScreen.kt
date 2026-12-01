package com.fitnessapp.summary.ui.nutrition

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fitnessapp.summary.FitnessSummaryApp
import com.fitnessapp.summary.analytics.TrendPoint
import com.fitnessapp.summary.data.DailySummary
import com.fitnessapp.summary.data.DayView
import com.fitnessapp.summary.nutrition.*
import com.fitnessapp.summary.sync.BodyDay
import com.fitnessapp.summary.ui.components.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import org.json.JSONObject

@Composable
fun NutritionScreen(app: FitnessSummaryApp) {
    val owner by app.nutritionRepository.owner.collectAsState()
    // No remembered draft, image or total crosses a change of account.
    key(owner) { OwnerNutritionScreen(app, owner) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OwnerNutritionScreen(app: FitnessSummaryApp, owner: String) {
    val repo = app.nutritionRepository
    val today = rememberCurrentDate()
    var selectedDate by rememberSaveable(stateSaver = LocalDateSaver) { mutableStateOf(today) }
    var section by rememberSaveable { mutableStateOf("Дневник") }
    var editorId by rememberSaveable { mutableStateOf<String?>(null) }
    var recipeEditorId by rememberSaveable { mutableStateOf<String?>(null) }
    var recipeSeed by rememberSaveable { mutableStateOf<String?>(null) }
    var recipeSeedVersion by rememberSaveable { mutableLongStateOf(0) }
    var recipePortionId by rememberSaveable { mutableStateOf<String?>(null) }
    var recipePortionSeed by rememberSaveable { mutableStateOf<String?>(null) }
    var recipePortionVersion by rememberSaveable { mutableLongStateOf(0) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var creating by remember { mutableStateOf(false) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun run(action: suspend () -> Unit) { scope.launch {
        try { action() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { snack.showSnackbar(e.message ?: "Не удалось выполнить действие. Проверьте запись и повторите попытку.") }
    } }
    val mealsRead = readScreen(remember(repo) { repo.observeMeals() }, retry)
    val daysRead = readScreen(remember(repo) { repo.observeDays() }, retry)
    val profileRead = readScreen(remember(repo) { repo.observeProfile() }, retry)
    val recipesRead = readScreen(remember(repo) { repo.observeRecipes() }, retry)
    val conflictsRead = readScreen(remember(repo) { repo.observeConflicts() }, retry)
    val problemsRead = readScreen(remember(repo) { repo.observeProblems() }, retry)
    val decisionsRead = readScreen(remember(repo) { repo.observeTargetDecisions() }, retry)
    val archiveRead = readScreen(remember(app) { app.unifiedRead.observeArchive() }, retry)
    val sync by app.nutritionSync.state.collectAsState(initial = NutritionSyncState(ownerId = owner))
    val meals = mealsRead.value.orEmpty()
    val days = daysRead.value.orEmpty()
    val recipes = recipesRead.value.orEmpty()
    val profile = profileRead.value ?: NutritionProfile(localOwnerId = owner)
    val allTotals = remember(meals, days) { NutritionAnalytics.days(meals, days) }
    val date = selectedDate.toString()
    val selectedMeals = meals.filter { it.date == date }
    val dayTotal = allTotals.firstOrNull { it.date == date }
        ?: NutritionDayTotal(date, 0, false, NutritionAnalytics.totals(emptyList()))
    val energyFlow = remember(app, today) {
        val from = today.minusDays(365).toEpochDay()
        val to = today.toEpochDay()
        combine(app.unifiedRead.observeHealthDays(from, to, waitForSnapshot = true), app.unifiedRead.observeGarminDays(from, to, waitForSnapshot = true),
            app.unifiedRead.observeGarminSleeps(from, to, waitForSnapshot = true), app.database.fitDayDao().observeRange(from, to)) { h, g, s, f ->
            DayView.mergeRange(h.map { it.summary }, g, s, f)
        }
    }
    val expenditureRead = readScreen(energyFlow, retry)
    val bodyRead = readScreen(remember(app, today) {
        app.unifiedRead.observeBodyDays(today.minusDays(365).toEpochDay(), today.toEpochDay(), waitForSnapshot = true)
    }, retry)
    val expenditure = expenditureRead.value.orEmpty()
    val body = bodyRead.value.orEmpty()
    val targets = remember(profile, expenditure, body, today) { NutritionAnalytics.targets(profile, expenditure, body, today) }
    val adaptiveFitness = remember(owner, expenditure, body, archiveRead.value) { NutritionAdaptiveInputs.from(owner, expenditure, body, archiveRead.value) }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Питание") }, actions = {
            IconButton(onClick = { app.nutritionSync.enqueueNow() }, enabled = !sync.running) {
                Icon(Icons.Default.Sync, "Синхронизировать питание")
            }
            IconButton(onClick = { settings = true }) { Icon(Icons.Default.Settings, "Настройки питания") }
        })
    }, snackbarHost = { SnackbarHost(snack) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("nutrition-list"), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Дневник", "Динамика", "Нутриенты", "Мои блюда").forEach { name ->
                        FilterChip(section == name, { section = name }, label = { Text(name) })
                    }
                }
                ReadStatus(listOf(mealsRead, daysRead, profileRead, recipesRead, conflictsRead, problemsRead), { retry++ })
            }
            item {
                val state = when {
                    owner == NutritionRepository.LOCAL_OWNER -> "На этом телефоне · войдите в аккаунт для синхронизации"
                    repo.serverUrl.isBlank() -> "Дневник на телефоне · подключите bioinfo в настройках"
                    sync.running -> "Синхронизация… Локальные записи доступны"
                    sync.pending > 0 -> "Ожидают отправки: ${sync.pending}"
                    sync.lastSuccessMillis != null -> "Дневник синхронизирован"
                    else -> "Локальные записи доступны"
                }
                Text(state, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                sync.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (sync.notice.isNotBlank()) Text(sync.notice, style = MaterialTheme.typography.bodySmall)
                problemsRead.value.orEmpty().forEach { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            items(conflictsRead.value.orEmpty(), key = { "conflict:${it.kind}:${it.id}" }) { conflict ->
                NutritionCard {
                    Text("Две версии: ${conflict.title}", style = MaterialTheme.typography.titleSmall)
                    Text("Запись менялась на нескольких устройствах. Обе версии сохранены до выбора.", style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton(onClick = { run { repo.resolveConflict(conflict.kind, conflict.id, true) } }) { Text("Оставить телефон") }
                        TextButton(onClick = { run { repo.resolveConflict(conflict.kind, conflict.id, false) } }) { Text("Взять сервер") }
                    }
                }
            }
            if (section in setOf("Дневник", "Нутриенты", "Мои блюда")) item {
                DateNavigator(title = selectedDate.format(DateTimeFormatter.ofPattern("d MMMM, EEEE", Locale.forLanguageTag("ru"))),
                    canGoForward = selectedDate < today, previousLabel = "Предыдущий день", nextLabel = "Следующий день",
                    currentLabel = "Сегодня", selected = selectedDate, today = today,
                    onPrevious = { selectedDate = selectedDate.minusDays(1) }, onNext = { selectedDate = selectedDate.plusDays(1).coerceAtMost(today) },
                    onPick = { selectedDate = it }, onCurrent = { selectedDate = today }, atCurrent = selectedDate == today)
            }
            when (section) {
                "Дневник" -> {
                    item { NutritionSummary(dayTotal, targets) }
                    item {
                        Button(onClick = { if (!creating) run {
                            creating = true
                            try { editorId = repo.saveMeal(NutritionMeal(date = date, localOwnerId = owner)).id } finally { creating = false }
                        } }, enabled = !creating && mealsRead.loaded, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("Записать еду или БАД")
                        }
                    }
                    if (selectedMeals.isEmpty() && mealsRead.loaded) item {
                        NutritionCard {
                            Text("Что вы ели?", style = MaterialTheme.typography.titleMedium)
                            Text("Сфотографируйте еду, карточку блюда или упаковку. Можно просто написать состав и количество. После распознавания проверьте порцию и подтвердите запись.")
                        }
                    }
                    items(selectedMeals, key = { it.id }) { meal ->
                        OutlinedCard(onClick = { editorId = meal.id }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(meal.time, style = MaterialTheme.typography.labelMedium)
                                    Text(if (meal.status == "confirmed") "Подтверждено" else "Черновик", style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary)
                                }
                                Text(meal.title, style = MaterialTheme.typography.titleMedium)
                                Text(meal.items.joinToString(" · ") { "${it.name} ${nf(it.quantity)} ${nu(it.basisUnit)}" }.ifBlank { meal.text.ifBlank { "Добавьте фото или описание" } },
                                    style = MaterialTheme.typography.bodyMedium)
                                val e = NutritionAnalytics.totals(meal.items).firstOrNull { it.id == "energy_kcal" }
                                Text("${amount(e)} ккал" + if (meal.photos.isNotEmpty()) " · фото: ${meal.photos.size}" else "",
                                    style = MaterialTheme.typography.bodySmall)
                                if (meal.recognitionState != "none") Text(recognitionLabel(meal), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    item {
                        NutritionCard {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(dayTotal.complete, { complete -> run { repo.setDayComplete(date, complete) } },
                                    enabled = dayTotal.meals > 0 && selectedMeals.none { it.status == "draft" })
                                Column(Modifier.weight(1f)) {
                                    Text("Всё за день записано", style = MaterialTheme.typography.titleSmall)
                                    Text("Отметьте после всех приёмов пищи и БАД. Черновики в итоги не входят. Изменение записи снимает эту отметку.", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
                "Динамика" -> item {
                    ReadStatus(listOf(expenditureRead, bodyRead, archiveRead, decisionsRead), { retry++ })
                    NutritionTrends(allTotals, expenditure, body, today, targets, profile)
                    val notReady = listOf(mealsRead, daysRead, profileRead, problemsRead, expenditureRead, bodyRead, archiveRead, decisionsRead, conflictsRead)
                        .any { !it.loaded || it.failed }
                    val blocks = buildList {
                        if (notReady) add("Не все источники прочитаны: дождитесь данных или повторите чтение.")
                        if (problemsRead.value.orEmpty().isNotEmpty()) add("Есть непрочитанные записи дневника; перед адаптацией проверьте их.")
                        if (conflictsRead.value.orEmpty().isNotEmpty()) add("Сначала разрешите конфликты синхронизации дневника.")
                    }
                    NutritionAdaptivePanel(repo, profile, allTotals, adaptiveFitness, decisionsRead.value.orEmpty(), today, blocks) { settings = true }
                }
                "Нутриенты" -> {
                    item {
                        Text("${if (dayTotal.complete) "День отмечен полным" else "День ещё не отмечен полным"} · еда и БАД показаны отдельно",
                            style = MaterialTheme.typography.bodyMedium)
                        Text("«Нет данных» означает неизвестный состав. Для неполного состава показана только известная часть; это не доказательство дефицита.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    val enriched = kotlin.run {
                        val actual = dayTotal.nutrients.associateBy { it.id }
                        (NutritionReferences.definitions.map { d -> actual[d.id] ?: NutrientTotal(d.id, d.name, d.unit, null, null, null, 0,
                            dayTotal.nutrients.firstOrNull()?.totalItems ?: 0, false) } + dayTotal.nutrients.filter { NutritionReferences.find(it.id) == null })
                    }
                    items(enriched, key = { it.id }) { nutrient ->
                        NutrientDetail(nutrient, targets.value(nutrient.id) ?: NutritionReferences.target(nutrient.id, profile), profile)
                    }
                }
                "Мои блюда" -> {
                    item { Text("Подтверждённые блюда и ваши исправления запоминаются. Повтор создаёт новый черновик на выбранную дату.", style = MaterialTheme.typography.bodyMedium) }
                    item { OutlinedButton(onClick = { recipeSeed = null; recipeSeedVersion = 0; recipeEditorId = "new:" + UUID.randomUUID() }) {
                        Text("Создать рецепт")
                    } }
                    if (recipes.isEmpty() && recipesRead.loaded) item { Text("Сохранённых блюд пока нет. Подтвердите первую запись в дневнике.") }
                    items(recipes, key = { it.id }) { recipe ->
                        NutritionCard(Modifier.testTag("nutrition-recipe:${recipe.id}")) {
                            Text(recipe.name, style = MaterialTheme.typography.titleMedium)
                            Text(recipe.items.joinToString(" · ") { "${it.name} ${nf(it.quantity)} ${nu(it.basisUnit)}" }, style = MaterialTheme.typography.bodySmall)
                            recipe.yieldGrams?.let { Text("Готовый выход: ${nf(it)} г · порция по измеренной массе", style = MaterialTheme.typography.bodySmall) }
                            Row {
                                TextButton(onClick = {
                                    if (recipe.yieldGrams != null) {
                                        recipePortionSeed = NutritionJson.recipe(recipe).toString()
                                        recipePortionVersion = recipe.localVersion
                                        recipePortionId = recipe.id
                                    } else run { editorId = repo.saveMeal(repo.mealFromRecipe(recipe, date)).id }
                                }) { Text(if (recipe.yieldGrams != null) "Записать порцию" else "Повторить и исправить") }
                                TextButton(onClick = {
                                    recipeSeed = NutritionJson.recipe(recipe).toString(); recipeSeedVersion = recipe.localVersion; recipeEditorId = recipe.id
                                }) { Text("Рецепт и выход") }
                            }
                            Row {
                                ConfirmAction("Удалить", "Удалить сохранённое блюдо?", "Записи в дневнике сохранятся.") { run { repo.deleteRecipe(recipe.id) } }
                            }
                        }
                    }
                }
            }
        }
    }
    editorId?.let { id ->
        val meal = meals.firstOrNull { it.id == id }
        if (meal != null) NutritionMealEditor(app, owner, meal, onClose = { editorId = null })
        else if (mealsRead.loaded) LaunchedEffect(id) {
            if (repo.getMeal(id) == null) editorId = null
        }
    }
    recipeEditorId?.let { id ->
        val live = recipes.firstOrNull { it.id == id }
        LaunchedEffect(live?.localVersion) {
            if (live != null) { recipeSeed = NutritionJson.recipe(live).toString(); recipeSeedVersion = live.localVersion }
        }
        val initialRecipe = if (id.startsWith("new:")) NutritionRecipe(id = id.removePrefix("new:"), name = "", items = emptyList(), localOwnerId = owner)
            else live ?: recipeSeed?.let { NutritionJson.recipe(JSONObject(it), id).copy(localVersion = recipeSeedVersion, localOwnerId = owner) }
        if (initialRecipe != null) NutritionRecipeEditor(app, owner, initialRecipe, onClose = { recipeEditorId = null; recipeSeed = null })
    }
    recipePortionId?.let { id ->
        recipePortionSeed?.let { encoded ->
            val recipe = remember(encoded, recipePortionVersion, owner) {
                NutritionJson.recipe(JSONObject(encoded), id).copy(localVersion = recipePortionVersion, localOwnerId = owner)
            }
            RecipePortionDialog(recipe, onClose = { recipePortionId = null; recipePortionSeed = null }, onSave = { grams ->
                editorId = repo.saveMeal(repo.mealFromRecipe(recipe, date, grams)).id
                recipePortionId = null; recipePortionSeed = null
            })
        }
    }
    if (settings) NutritionSettings(app, owner, profile, targets, onClose = { settings = false })
}

@Composable
internal fun NutritionCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
private fun NutritionSummary(day: NutritionDayTotal, targets: NutritionTargets) {
    NutritionCard {
        Text("Подтверждено за день", style = MaterialTheme.typography.titleMedium)
        val energy = day.nutrient("energy_kcal")
        Text("${amount(energy)} ккал", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        targets.energyKcal?.let { Text("${if (targets.manualEnergy) "Ручная цель" else "Ориентир по расходу"}: ${nf(it)} ккал", style = MaterialTheme.typography.bodySmall) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf("protein_g" to "Белки", "fat_g" to "Жиры", "carbohydrate_g" to "Углеводы").forEach { (id, name) ->
                Column(Modifier.weight(1f)) { Text(name, style = MaterialTheme.typography.labelMedium); Text("${amount(day.nutrient(id))} г") }
            }
        }
        val fiber = day.nutrient("fiber_g")
        Text("Клетчатка: ${amount(fiber)} г" + (targets.fiberG?.let { " / ${nf(it)} г" } ?: ""))
        day.nutrient("available_carbohydrate_g")?.takeIf { it.amount != null }?.let {
            Text("Усвояемые углеводы: ${amount(it)} г · отдельно от общих", style = MaterialTheme.typography.bodySmall)
        }
        if (day.nutrients.any { it.amount != null && !it.complete }) Text("Часть состава неизвестна: значения со знаком ≥ — только известная часть.", style = MaterialTheme.typography.bodySmall)
        if (day.nutrients.any { it.estimated }) Text("≈ Есть оценённые порции или значения; результат можно уточнить.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun NutrientDetail(n: NutrientTotal, target: Double?, profile: NutritionProfile) {
    NutritionCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(n.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text("${amount(n)} ${nu(n.unit)}", fontWeight = FontWeight.Medium)
        }
        Text("Еда: ${n.foodAmount?.let(::nf) ?: "нет данных"} · БАД: ${n.supplementAmount?.let(::nf) ?: "нет данных"} ${nu(n.unit)}",
            style = MaterialTheme.typography.bodySmall)
        Text("Состав известен у ${n.knownItems} из ${n.totalItems} позиций" + if (n.estimated) " · есть оценка" else "", style = MaterialTheme.typography.bodySmall)
        if (n.unitConflict) Text("Единицы источников расходятся; итог требует проверки.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        if (target != null && target > 0) {
            val percent = n.amount?.takeIf { n.complete }?.div(target)?.times(100)
            Text("Ориентир: ${nf(target)} ${nu(n.unit)}" + (percent?.let { " · ${nf(it)}%" } ?: " · недостаточно данных для процента"), style = MaterialTheme.typography.bodySmall)
            if (percent != null) LinearProgressIndicator(progress = { (percent / 100).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        }
        NutritionReferences.limitNotice(n, profile)?.let {
            Text(it.text, style = MaterialTheme.typography.bodySmall,
                color = if (it.exceeded) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        NutritionReferences.find(n.id)?.note?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun NutritionTrends(allDays: List<NutritionDayTotal>, expenditure: List<DailySummary>, body: List<BodyDay>,
                            today: LocalDate, targets: NutritionTargets, profile: NutritionProfile) {
    var window by rememberSaveable { mutableIntStateOf(30) }
    var nutrientId by rememberSaveable { mutableStateOf("fiber_g") }
    var showKnown by rememberSaveable { mutableStateOf(false) }
    val from = today.minusDays((window - 1).toLong())
    val days = allDays.filter { it.date >= from.toString() && it.date <= today.toString() }
    val available = (NutritionReferences.definitions.map { it.id to it.name } + days.flatMap { it.nutrients }.map { it.id to it.name }).distinctBy { it.first }
    val nutrient = days.flatMap { it.nutrients }.firstOrNull { it.id == nutrientId }
    val definition = NutritionReferences.find(nutrientId)
    val name = definition?.name ?: nutrient?.name ?: nutrientId
    val unit = definition?.unit ?: nutrient?.unit.orEmpty()
    val period = NutritionAnalytics.period(days, nutrientId)
    val estimatedFullDays = days.count { it.complete && it.nutrient(nutrientId)?.let { n -> n.complete && n.estimated && n.amount != null } == true }
    val estimatedEnergyDays = days.count { it.complete && it.nutrient("energy_kcal")?.let { n -> n.complete && n.estimated && n.amount != null } == true }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(7, 30, 90, 365).forEach { d -> FilterChip(window == d, { window = d }, label = { Text("$d дней") }) }
        }
        Text("${from.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))} — ${today.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))}", style = MaterialTheme.typography.bodySmall)
        ChoiceField("Нутриент", nutrientId, available) { nutrientId = it }
        NutritionCard {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(period.average?.let { "Среднее: ${if (estimatedFullDays > 0) "≈ " else ""}${nf(it)} ${nu(unit)}" } ?: "Среднее: нет полных данных", style = MaterialTheme.typography.titleLarge)
            Text("Полных дней с известным составом: ${period.daysWithFullComposition} из $window. Дневник отмечен полным: ${period.completeDiaryDays}.", style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(showKnown, { showKnown = it })
                Text("Показать также известную часть неполных дней", style = MaterialTheme.typography.bodySmall)
            }
            val points = NutritionAnalytics.series(days, nutrientId, showKnown)
            NutritionChart(points, from, today, unit,
                goal = if (showKnown) null else targets.value(nutrientId) ?: NutritionReferences.target(nutrientId, profile))
            val estimatedShown = days.count { (showKnown || it.complete) && it.nutrient(nutrientId)?.let { n -> n.amount != null && n.estimated && (showKnown || n.complete) } == true }
            if (estimatedShown > 0) Text("≈ В $estimatedShown из ${points.size} показанных дней есть оценка порции или состава. Полнота данных не означает точность оценки.", style = MaterialTheme.typography.bodySmall)
            if (showKnown) Text("Включены частичные итоги: линия не показывает фактическое полное потребление. Основное среднее выше по-прежнему использует только полные данные.", style = MaterialTheme.typography.bodySmall)
        }
        NutritionCard {
            Text("Энергия: съедено и потрачено", style = MaterialTheme.typography.titleMedium)
            val intake = NutritionAnalytics.series(days, "energy_kcal")
            val spent = expenditure.filter { it.dateEpochDay in from.toEpochDay() until today.toEpochDay() && it.totalCaloriesKcal > 0 }
                .map { TrendPoint(it.dateEpochDay, it.totalCaloriesKcal.toFloat()) }
            if (intake.isEmpty() && spent.isEmpty()) Text("Для графика нужны подтверждённые полные дни или данные о расходе.")
            else TrendChart(intake, from.toEpochDay(), today.toEpochDay(), MaterialTheme.colorScheme.primary,
                { "${nf(it.toDouble())} ккал" }, secondary = spent, secondaryLabel = "Общий расход", smoothWindowDays = if (window >= 30) 7 else 0, floorAtZero = true)
            Text("Сплошная линия — питание, пунктир — общий расход за завершённый день. Активные калории повторно не прибавляются.", style = MaterialTheme.typography.bodySmall)
            if (estimatedEnergyDays > 0) Text("≈ Питание содержит оценочные значения в $estimatedEnergyDays полных днях этого периода.", style = MaterialTheme.typography.bodySmall)
        }
        NutritionCard {
            Text("Баланс энергии", style = MaterialTheme.typography.titleMedium)
            NutritionChart(NutritionAnalytics.balance(days, expenditure, today), from, today, "kcal", floorAtZero = false)
            Text("Съедено минус общий расход. Только завершённые дни с полным дневником и известной энергией всех позиций.", style = MaterialTheme.typography.bodySmall)
            Text("Баланс — сравнение зарегистрированных величин, не точный прогноз изменения массы.", style = MaterialTheme.typography.bodySmall)
            if (estimatedEnergyDays > 0) Text("≈ Баланс также зависит от оценок порций и состава питания.", style = MaterialTheme.typography.bodySmall)
        }
        NutritionCard {
            Text("Масса тела", style = MaterialTheme.typography.titleMedium)
            val points = body.filter { it.day in from.toEpochDay()..today.toEpochDay() && it.weightGrams > 0 }
                .map { TrendPoint(it.day, it.weightGrams / 1000f) }
            NutritionChart(points, from, today, "кг", floorAtZero = false)
            targets.weightChangeKg?.let { Text("Изменение средних за 4 недели: ${if (it > 0) "+" else ""}${nf(it)} кг", style = MaterialTheme.typography.bodySmall) }
            Text("Только реальные измерения из подключённых источников.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun NutritionChart(points: List<TrendPoint>, from: LocalDate, to: LocalDate, unit: String, goal: Double? = null, floorAtZero: Boolean = true) {
    if (points.isEmpty()) Text("Для этого графика пока нет подходящих записей.", style = MaterialTheme.typography.bodyMedium)
    else TrendChart(points, from.toEpochDay(), to.toEpochDay(), MaterialTheme.colorScheme.primary,
        { "${nf(it.toDouble())} ${nu(unit)}" }, goal = goal?.toFloat(), floorAtZero = floorAtZero,
        smoothWindowDays = if (to.toEpochDay() - from.toEpochDay() >= 29) 7 else 0)
}

@Composable
internal fun ChoiceField(label: String, selected: String, options: List<Pair<String, String>>, onSelect: (String) -> Unit) {
    var opened by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { opened = true }, modifier = Modifier.fillMaxWidth()) {
            Text("$label: ${options.firstOrNull { it.first == selected }?.second ?: selected}")
        }
        DropdownMenu(opened, { opened = false }, modifier = Modifier.heightIn(max = 400.dp)) {
            options.forEach { (id, title) -> DropdownMenuItem(text = { Text(title) }, onClick = { onSelect(id); opened = false }) }
        }
    }
}

internal fun nf(value: Double): String = NutritionReferences.format(value)
internal fun nu(unit: String): String = NutritionReferences.unit(unit)
internal fun amount(value: NutrientTotal?): String = value?.amount?.let {
    (if (!value.complete) "≥ " else "") + (if (value.estimated) "≈ " else "") + nf(it)
} ?: "—"
internal fun recognitionLabel(meal: NutritionMeal): String = when (meal.recognitionState) {
    "queued" -> "Распознавание в очереди"
    "running" -> "Распознаём состав…"
    "review" -> "Результат готов · требуется проверка"
    "ready", "done" -> "Распознано · проверьте состав и порцию"
    "failed" -> meal.recognitionMessage.ifBlank { "Распознавание не завершено · можно повторить" }
    else -> meal.recognitionMessage.ifBlank { "Проверьте результат распознавания" }
}
