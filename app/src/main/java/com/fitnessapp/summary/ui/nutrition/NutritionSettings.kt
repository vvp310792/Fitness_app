package com.fitnessapp.summary.ui.nutrition

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fitnessapp.summary.FitnessSummaryApp
import com.fitnessapp.summary.nutrition.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NutritionSettings(app: FitnessSummaryApp, owner: String, profile: NutritionProfile,
                               targets: NutritionTargets, onClose: () -> Unit) {
    val repo = app.nutritionRepository
    val initialJson = rememberSaveable(owner) { NutritionJson.profile(profile).toString() }
    val initialVersion = rememberSaveable(owner) { profile.localVersion }
    val initial = remember(initialJson, initialVersion, owner) { NutritionJson.profile(JSONObject(initialJson)).copy(localVersion = initialVersion, localOwnerId = owner) }
    var url by rememberSaveable { mutableStateOf(repo.serverUrl) }
    var energy by rememberSaveable { mutableStateOf(profile.energyKcal?.let(::inputNumber).orEmpty()) }
    var protein by rememberSaveable { mutableStateOf(profile.proteinG?.let(::inputNumber).orEmpty()) }
    var fat by rememberSaveable { mutableStateOf(profile.fatG?.let(::inputNumber).orEmpty()) }
    var carbs by rememberSaveable { mutableStateOf(profile.carbohydrateG?.let(::inputNumber).orEmpty()) }
    var fiber by rememberSaveable { mutableStateOf(profile.fiberG?.let(::inputNumber).orEmpty()) }
    var adjustment by rememberSaveable { mutableStateOf(inputNumber(profile.energyAdjustmentKcal)) }
    var reference by rememberSaveable { mutableStateOf(profile.referenceProfile) }
    var goal by rememberSaveable { mutableStateOf(profile.goal) }
    var adaptiveEnabled by rememberSaveable { mutableStateOf(initial.adaptivePolicy?.enabled ?: false) }
    var trendMin by rememberSaveable { mutableStateOf(initial.adaptivePolicy?.trendMinKgPerWeek?.let(::inputNumber).orEmpty()) }
    var trendMax by rememberSaveable { mutableStateOf(initial.adaptivePolicy?.trendMaxKgPerWeek?.let(::inputNumber).orEmpty()) }
    var adaptiveStep by rememberSaveable { mutableStateOf(initial.adaptivePolicy?.stepKcal?.let(::inputNumber).orEmpty()) }
    var adjustmentMin by rememberSaveable { mutableStateOf(initial.adaptivePolicy?.lowerAdjustmentKcal?.let(::inputNumber).orEmpty()) }
    var adjustmentMax by rememberSaveable { mutableStateOf(initial.adaptivePolicy?.upperAdjustmentKcal?.let(::inputNumber).orEmpty()) }
    var reviewDays by rememberSaveable { mutableStateOf(initial.adaptivePolicy?.reviewIntervalDays?.toString().orEmpty()) }
    var custom by rememberSaveable { mutableStateOf(JSONObject(profile.nutrientTargets).toString()) }
    var customId by rememberSaveable { mutableStateOf("vitamin_d_ug") }
    var customValue by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var copyLocal by remember { mutableStateOf(false) }
    var catalog by remember { mutableStateOf<JSONObject?>(null) }
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    fun perform(action: suspend () -> Unit) { scope.launch {
        busy = true; error = null
        try { action() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Не удалось сохранить настройки" }
        finally { busy = false }
    } }
    Dialog(onDismissRequest = { if (!busy) onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(topBar = { TopAppBar(title = { Text("Настройки питания") }, navigationIcon = {
                IconButton(onClick = onClose, enabled = !busy) { Icon(Icons.Default.Close, "Закрыть настройки") }
            }) }) { padding ->
                LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding(), contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    item {
                        NutritionCard {
                            Text("Хранение и подключение", style = MaterialTheme.typography.titleMedium)
                            Text("Дневник работает на телефоне без сети. Полный справочник и синхронизированная копия дневника находятся на bioinfo. Использованные продукты остаются в локальном кэше.")
                            OutlinedTextField(url, { url = it }, label = { Text("HTTPS-адрес сервера через ваш туннель") },
                                placeholder = { Text("https://…") }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                            Text("Для синхронизации нужен вход в аккаунт приложения. Фото хранятся в закрытой папке приложения; настроенный сервер архивирует их в Яндекс Диск → Fitness App/Питание. Ненастроенный архив не удаляет оригиналы.", style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { perform { catalog = repo.catalogStatus() } }, enabled = !busy && repo.serverUrl.isNotBlank() && owner != NutritionRepository.LOCAL_OWNER) {
                                Text("Проверить подключённый справочник")
                            }
                            catalog?.let { status ->
                                NutritionJson.objects(status.optJSONArray("sources")).forEach { source ->
                                    Text("${source.optString("source")} · ${source.optString("version")} · ${source.optLong("foodCount")} продуктов", style = MaterialTheme.typography.bodySmall)
                                    source.optString("license").takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                                }
                                Text(if (status.optBoolean("archiveConfigured")) "Архив Яндекс Диска настроен" else "Архив Яндекс Диска пока не подключён", style = MaterialTheme.typography.bodySmall)
                            }
                            if (owner != NutritionRepository.LOCAL_OWNER) TextButton(onClick = { copyLocal = true }, enabled = !busy) { Text("Скопировать дневник без аккаунта в текущий аккаунт") }
                        }
                    }
                    item {
                        NutritionCard {
                            Text("Цели на день", style = MaterialTheme.typography.titleMedium)
                            Text("Расходный ориентир: средний зарегистрированный общий расход за 14 прошлых дат при наличии хотя бы 7 дней с данными. Сейчас доступно ${targets.expenditureDays} дней. Прошлая дата сама по себе не доказывает полноту измерений.", style = MaterialTheme.typography.bodySmall)
                            targets.energyKcal?.let { Text("Текущий ориентир: ${nf(it)} ккал") }
                            ChoiceField("Направление", goal, listOf("maintain" to "Поддержание", "lose" to "Снижение", "gain" to "Набор")) { goal = it }
                            NumberField("Поправка к расходу, ккал (может быть отрицательной)", adjustment, { adjustment = it })
                            Text("Поправка задаётся вами. Настроенное ниже правило может предложить шаг; без подтверждения цель не меняется. Ручная цель энергии имеет приоритет над поправкой.", style = MaterialTheme.typography.bodySmall)
                            NumberField("Моя цель энергии, ккал", energy, { energy = it }, "Пусто — оценка по расходу")
                            NumberField("Белки, г", protein, { protein = it }, "Пусто — 20% энергии")
                            NumberField("Жиры, г", fat, { fat = it }, "Пусто — 30% энергии")
                            NumberField("Общие углеводы, г", carbs, { carbs = it }, "Пусто — 50% энергии")
                            NumberField("Клетчатка, г", fiber, { fiber = it }, "Пусто — выбранный справочный ориентир")
                            Text("20/30/50% — редактируемое начальное распределение. Оно не является индивидуальной лечебной или спортивной нормой. Усвояемые углеводы учитываются отдельно.", style = MaterialTheme.typography.bodySmall)
                            targets.averageWeightKg?.let { Text("Средняя масса за 4 недели: ${nf(it)} кг", style = MaterialTheme.typography.bodySmall) }
                            NutritionTargetExplanation(profile, targets)
                        }
                    }
                    item {
                        NutritionCard {
                            Text("Моё правило адаптации", style = MaterialTheme.typography.titleMedium)
                            Row {
                                Switch(adaptiveEnabled, { adaptiveEnabled = it }, enabled = !busy)
                                Text("Предлагать подтверждаемые изменения", modifier = Modifier.padding(12.dp))
                            }
                            Text("Все числа задаёте вы. Правило сравнивает наблюдаемый тренд массы с вашим диапазоном и предлагает ваш шаг; кг не переводятся в ккал.", style = MaterialTheme.typography.bodySmall)
                            NumberField("Нижняя граница тренда, кг/неделю", trendMin, { trendMin = it })
                            NumberField("Верхняя граница тренда, кг/неделю", trendMax, { trendMax = it }, "Снижение: обе границы отрицательные; набор: положительные; поддержание: диапазон включает 0.")
                            NumberField("Мой шаг поправки, ккал", adaptiveStep, { adaptiveStep = it })
                            NumberField("Нижняя граница поправки, ккал", adjustmentMin, { adjustmentMin = it })
                            NumberField("Верхняя граница поправки, ккал", adjustmentMax, { adjustmentMax = it })
                            NumberField("Интервал пересмотра, целых дней", reviewDays, { reviewDays = it })
                            Text("Границы поправки поддерживают −1500…1500 ккал, шаг — до 3000, интервал — 1…365 дней. Это ограничения формата приложения, не рекомендованные значения.", style = MaterialTheme.typography.bodySmall)
                            Text("Предложение доступно в «Динамике» после проверки 28 прошлых дней питания/расхода, измерений массы и учтённых тренировок. Отсутствующий эпизод нельзя автоматически считать отдыхом: полноту периода подтверждаете вы.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    item {
                        NutritionCard {
                            Text("Витамины и минералы", style = MaterialTheme.typography.titleMedium)
                            ChoiceField("Справочные ориентиры", reference, listOf("none", "adult_male", "adult_female").map { it to NutritionReferences.profileLabel(it) }) { reference = it }
                            Text("Встроенные профили — для здоровых взрослых 31–50 лет, без беременности и грудного вскармливания. Для другого возраста или индивидуальных рекомендаций задайте свои цели.", style = MaterialTheme.typography.bodySmall)
                            Text(NutritionReferences.VERSION, style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { uriHandler.openUri(NutritionReferences.DRI_URL) }) { Text("Источник справочных значений") }
                            Text("RDA — рекомендуемое потребление; AI — достаточный уровень; UL — верхний предел с указанной областью применения. Дневник не диагностирует дефицит. Отсутствие предупреждения не подтверждает безопасность дозы.", style = MaterialTheme.typography.bodySmall)
                            ChoiceField("Своя цель", customId, NutritionReferences.definitions.filter { it.id !in NutritionAnalytics.coreIds }.map { it.id to "${it.name}, ${nu(it.unit)}" }) {
                                customId = it; customValue = JSONObject(custom).let { j -> if (j.has(it)) inputNumber(j.getDouble(it)) else "" }
                            }
                            NumberField("Значение за день", customValue, { customValue = it }, "Пусто — удалить свою цель")
                            TextButton(onClick = {
                                try {
                                    val value = optionalNumber(customValue)
                                    val j = JSONObject(custom)
                                    if (value == null) j.remove(customId) else j.put(customId, value)
                                    custom = j.toString(); error = null
                                } catch (e: IllegalArgumentException) { error = e.message }
                            }) { Text("Применить к списку целей") }
                            val j = JSONObject(custom)
                            j.keys().asSequence().toList().forEach { id ->
                                Text("${NutritionReferences.find(id)?.name ?: id}: ${nf(j.getDouble(id))} ${nu(NutritionReferences.find(id)?.unit.orEmpty())}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    item {
                        if (profile.localVersion != initialVersion) Text("Настройки изменились после открытия. Ваши поля сохранены здесь; закройте и откройте настройки заново перед переносом правок.", color = MaterialTheme.colorScheme.error)
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        Button(onClick = { perform {
                            check(repo.owner.value == owner) { "Аккаунт изменился. Откройте настройки заново." }
                            val j = JSONObject(custom)
                            fun signed(text: String): Double? = if (text.isBlank()) null else requiredNumber(text, allowNegative = true)
                            val policy = if (!adaptiveEnabled && initial.adaptivePolicy == null && listOf(trendMin, trendMax, adaptiveStep, adjustmentMin, adjustmentMax, reviewDays).all { it.isBlank() }) null
                                else NutritionAdaptivePolicy(adaptiveEnabled, signed(trendMin), signed(trendMax), optionalNumber(adaptiveStep),
                                    signed(adjustmentMin), signed(adjustmentMax), if (reviewDays.isBlank()) null else requireNotNull(reviewDays.trim().toIntOrNull()) { "Интервал пересмотра должен быть целым числом дней" })
                            val updated = initial.copy(energyKcal = optionalNumber(energy), proteinG = optionalNumber(protein), fatG = optionalNumber(fat),
                                carbohydrateG = optionalNumber(carbs), fiberG = optionalNumber(fiber), referenceProfile = reference, goal = goal,
                                energyAdjustmentKcal = requiredNumber(adjustment, allowNegative = true),
                                nutrientTargets = j.keys().asSequence().associateWith { j.getDouble(it) }, adaptivePolicy = policy)
                            val endpoint = if (url.isBlank()) "" else NutritionApi.normalizeEndpoint(url.trim())
                            repo.saveProfile(updated)
                            repo.setServerUrl(endpoint)
                            app.nutritionSync.enqueueNow()
                            onClose()
                        } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Сохраняем…" else "Сохранить настройки") }
                    }
                }
            }
        }
    }
    if (copyLocal) AlertDialog(onDismissRequest = { copyLocal = false }, title = { Text("Скопировать локальный дневник?") },
        text = { Text("Записи и доступные оригиналы фото, созданные без входа, будут скопированы в текущий аккаунт и смогут синхронизироваться с его сервером. Локальная копия останется.") },
        confirmButton = { TextButton(onClick = { copyLocal = false; perform { repo.copyLocalDiaryToCurrentAccount() } }) { Text("Скопировать") } },
        dismissButton = { TextButton(onClick = { copyLocal = false }) { Text("Отмена") } })
}

@Composable
internal fun NumberField(label: String, value: String, onChange: (String) -> Unit, hint: String? = null, modifier: Modifier = Modifier) {
    OutlinedTextField(value, onChange, modifier = modifier.fillMaxWidth(), label = { Text(label) },
        supportingText = if (hint != null) ({ Text(hint) }) else null, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}
internal fun optionalNumber(text: String): Double? = if (text.isBlank()) null else requiredNumber(text)
internal fun requiredNumber(text: String, allowNegative: Boolean = false): Double {
    val value = text.trim().replace(',', '.').toDoubleOrNull()
    require(value != null && value.isFinite() && (allowNegative || value >= 0)) { "Проверьте числовые значения: используйте число и точку или запятую." }
    return value
}
