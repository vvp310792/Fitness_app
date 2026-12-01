package com.fitnessapp.summary.ui.nutrition

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fitnessapp.summary.FitnessSummaryApp
import com.fitnessapp.summary.nutrition.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NutritionRecipeEditor(app: FitnessSummaryApp, owner: String, initial: NutritionRecipe, onClose: () -> Unit) {
    val repo = app.nutritionRepository
    var name by rememberSaveable(initial.id) { mutableStateOf(initial.name) }
    var notes by rememberSaveable(initial.id) { mutableStateOf(initial.notes) }
    var yieldInput by rememberSaveable(initial.id) { mutableStateOf(initial.yieldGrams?.let(::inputNumber).orEmpty()) }
    var ingredientsJson by rememberSaveable(initial.id) { mutableStateOf(NutritionJson.array(initial.items.map(NutritionJson::item)).toString()) }
    var fractionsJson by rememberSaveable(initial.id) { mutableStateOf(JSONObject(initial.edibleFractions).toString()) }
    var factorsJson by rememberSaveable(initial.id) { mutableStateOf(encodeFactors(initial.retentionFactors)) }
    var version by rememberSaveable(initial.id) { mutableLongStateOf(initial.localVersion) }
    var dirty by rememberSaveable(initial.id) { mutableStateOf(false) }
    var itemEditor by rememberSaveable { mutableStateOf<String?>(null) }
    var fractionId by rememberSaveable { mutableStateOf<String?>(null) }
    var retentionId by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf(false) }
    var closePrompt by remember { mutableStateOf(false) }
    var reloadPrompt by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ingredients = remember(ingredientsJson) { NutritionJson.objects(JSONArray(ingredientsJson)).map(NutritionJson::item) }
    val fractions = remember(fractionsJson) {
        val json = JSONObject(fractionsJson)
        json.keys().asSequence().associateWith { json.getDouble(it) }
    }
    val factors = remember(factorsJson) { decodeFactors(factorsJson) }
    fun accept(value: NutritionRecipe) {
        name = value.name; notes = value.notes; yieldInput = value.yieldGrams?.let(::inputNumber).orEmpty()
        ingredientsJson = NutritionJson.array(value.items.map(NutritionJson::item)).toString()
        fractionsJson = JSONObject(value.edibleFractions).toString(); factorsJson = encodeFactors(value.retentionFactors)
        version = value.localVersion; dirty = false; error = null
        itemEditor = null; fractionId = null; retentionId = null; search = false
    }
    fun candidate(): NutritionRecipe {
        require(name.trim().length <= 300) { "Сократите название до 300 символов, чтобы его можно было сохранить в дневнике" }
        return initial.copy(name = name.trim(), notes = notes, items = ingredients, yieldGrams = optionalNumber(yieldInput),
            edibleFractions = fractions, retentionFactors = factors, isTemplate = true, localVersion = version, localOwnerId = owner)
    }
    fun save() { scope.launch {
        busy = true; error = null
        try {
            check(repo.owner.value == owner) { "Аккаунт изменился" }
            repo.saveRecipe(candidate()); onClose()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Рецепт не сохранён. Правки остались в редакторе." }
        finally { busy = false }
    } }
    fun clearProcessing(id: String) {
        fractionsJson = JSONObject(fractions.filterKeys { it != id }).toString()
        factorsJson = encodeFactors(factors.filterNot { it.itemId == id })
    }
    // A child editor still belongs to the parent version it opened from. Do not
    // adopt a newer CAS token underneath its unsaved ingredient/factor snapshot.
    val childOpen = itemEditor != null || fractionId != null || retentionId != null || search
    LaunchedEffect(initial.localVersion) { if (!dirty && !busy && !childOpen) accept(initial) }
    Dialog(onDismissRequest = { if (!busy) { if (dirty) closePrompt = true else onClose() } },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(topBar = { TopAppBar(title = { Text("Рецепт и выход блюда") }, navigationIcon = {
                IconButton(onClick = { if (dirty) closePrompt = true else onClose() }, enabled = !busy) { Icon(Icons.Default.Close, "Закрыть рецепт") }
            }) }) { padding ->
                LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding().testTag("nutrition-recipe-editor"),
                    contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    item {
                        OutlinedTextField(name, { name = it.take(500); dirty = true }, label = { Text("Название рецепта") },
                            supportingText = { Text("До 300 символов для записи в дневнике") }, modifier = Modifier.fillMaxWidth())
                        NumberField("Измеренный выход готового блюда, г", yieldInput, { yieldInput = it; dirty = true },
                            "Масса всего готового блюда. При повторе вы укажете массу съеденной части.")
                        Text("Ингредиенты ниже относятся ко всему рецепту. Порция распределяется между ними пропорционально готовому выходу, поэтому состав остаётся оценочным.", style = MaterialTheme.typography.bodySmall)
                        Text("Без готового выхода блюдо повторяет сохранённые количества. Съедобная доля и сохранность нутриентов требуют указанного выхода.", style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(notes, { notes = it.take(8000); dirty = true }, label = { Text("Приготовление и примечания") },
                            modifier = Modifier.fillMaxWidth(), minLines = 2)
                    }
                    item {
                        Text("Ингредиенты на весь рецепт", style = MaterialTheme.typography.titleMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { search = true }, enabled = !busy && ingredients.size < 100) { Text("Из справочника") }
                            OutlinedButton(onClick = { itemEditor = "new:" + UUID.randomUUID() }, enabled = !busy && ingredients.size < 100) { Text("Ввести состав") }
                        }
                    }
                    items(ingredients, key = { it.id }) { ingredient ->
                        NutritionCard {
                            Text(ingredient.name, style = MaterialTheme.typography.titleMedium)
                            Text("${nf(ingredient.quantity)} ${nu(ingredient.basisUnit)} на весь рецепт")
                            if (ingredient.sourceType == "supplement") Text("БАД не входит в приготовление: уберите его из рецепта с готовым выходом.", color = MaterialTheme.colorScheme.error)
                            Row {
                                TextButton(onClick = { itemEditor = NutritionJson.item(ingredient).toString() }, enabled = !busy) { Text("Количество и состав") }
                                TextButton(onClick = {
                                    ingredientsJson = NutritionJson.array(ingredients.filterNot { it.id == ingredient.id }.map(NutritionJson::item)).toString()
                                    clearProcessing(ingredient.id); dirty = true
                                }, enabled = !busy) { Text("Убрать") }
                            }
                            TextButton(onClick = { fractionId = ingredient.id }, enabled = !busy) {
                                Text("В блюдо вошло: ${nf((fractions[ingredient.id] ?: 1.0) * 100)}% ингредиента")
                            }
                            factors.filter { it.itemId == ingredient.id }.forEach { factor ->
                                val nutrient = ingredient.nutrients.firstOrNull { it.id == factor.nutrientId }
                                Text("${nutrient?.name ?: factor.nutrientId}: сохранность ${nf(factor.factor * 100)}% · ${factor.source}", style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = {
                                    factorsJson = encodeFactors(factors.filterNot { it.itemId == factor.itemId && it.nutrientId == factor.nutrientId }); dirty = true
                                }, enabled = !busy) { Text("Убрать коэффициент") }
                            }
                            TextButton(onClick = { retentionId = ingredient.id }, enabled = !busy && ingredient.nutrients.isNotEmpty()) { Text("Сохранность нутриентов") }
                        }
                    }
                    item {
                        Text("Коэффициенты приготовления вносятся только из указанного источника. Без коэффициента исходное значение используется как приближение; неизвестное значение остаётся неизвестным.", style = MaterialTheme.typography.bodySmall)
                        notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        if (initial.localVersion != version) {
                            Text("Рецепт изменился на другом устройстве. Ваши правки остаются здесь.", color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = { reloadPrompt = true }, enabled = !busy) { Text("Загрузить актуальный рецепт") }
                        }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        Button(onClick = { save() }, enabled = !busy && ingredients.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text("Сохранить рецепт") }
                        Text("Изменение рецепта не пересчитывает прежние записи дневника.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
    itemEditor?.let { encoded ->
        val item = remember(encoded) { if (encoded.startsWith("new:")) NutritionItem(id = encoded.removePrefix("new:")) else NutritionJson.item(JSONObject(encoded)) }
        NutritionItemEditor(item, onClose = { itemEditor = null }, onSave = { updated ->
            val old = ingredients.firstOrNull { it.id == updated.id }
            if (old != null && (old.name != updated.name || old.foodId != updated.foodId || old.basisUnit != updated.basisUnit ||
                    old.basisQuantity != updated.basisQuantity || old.nutrients != updated.nutrients)) {
                clearProcessing(updated.id)
                notice = "Состав ингредиента изменён; его прежняя съедобная доля и коэффициенты сохранности сброшены."
            }
            val next = if (old == null) ingredients + updated else ingredients.map { if (it.id == updated.id) updated else it }
            ingredientsJson = NutritionJson.array(next.map(NutritionJson::item)).toString(); dirty = true; itemEditor = null
        }, quantityLabel = "Количество на весь рецепт")
    }
    if (search) FoodSearchDialog(repo, onClose = { search = false }, onSelect = { food ->
        itemEditor = NutritionJson.item(food.toItem(food.basisQuantity)).toString(); search = false
    })
    fractionId?.let { id -> ingredients.firstOrNull { it.id == id }?.let { ingredient ->
        EdibleFractionDialog(ingredient.name, fractions[id] ?: 1.0, onClose = { fractionId = null }, onSave = { factor ->
            fractionsJson = JSONObject(if (factor == 1.0) fractions - id else fractions + (id to factor)).toString()
            fractionId = null; dirty = true
        })
    } }
    retentionId?.let { id -> ingredients.firstOrNull { it.id == id }?.let { ingredient ->
        RetentionDialog(ingredient, factors.filter { it.itemId == id }, onClose = { retentionId = null }, onSave = { factor ->
            factorsJson = encodeFactors(factors.filterNot { it.itemId == factor.itemId && it.nutrientId == factor.nutrientId } + factor)
            retentionId = null; dirty = true
        })
    } }
    if (closePrompt) AlertDialog(onDismissRequest = { closePrompt = false }, title = { Text("Сохранить рецепт?") },
        text = { Text("В редакторе есть несохранённые изменения.") },
        confirmButton = { TextButton(onClick = { closePrompt = false; save() }) { Text("Сохранить") } },
        dismissButton = { Row {
            TextButton(onClick = { closePrompt = false }) { Text("Продолжить") }
            TextButton(onClick = { closePrompt = false; onClose() }) { Text("Не сохранять") }
        } })
    if (reloadPrompt) AlertDialog(onDismissRequest = { reloadPrompt = false }, title = { Text("Загрузить актуальный рецепт?") },
        text = { Text("Несохранённые правки в этом редакторе будут заменены текущей сохранённой версией.") },
        confirmButton = { TextButton(onClick = { accept(initial); reloadPrompt = false }) { Text("Загрузить") } },
        dismissButton = { TextButton(onClick = { reloadPrompt = false }) { Text("Отмена") } })
}

@Composable
private fun EdibleFractionDialog(name: String, initial: Double, onClose: () -> Unit, onSave: (Double) -> Unit) {
    var percent by rememberSaveable { mutableStateOf(inputPercent(initial)) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onClose, title = { Text(name) }, text = { Column {
        Text("Какая доля указанного ингредиента пошла в блюдо? Если количество уже без несъедобной части, оставьте 100%.")
        NumberField("Съедобная доля, %", percent, { percent = it })
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    } }, confirmButton = { TextButton(onClick = {
        try {
            val value = requiredNumber(percent)
            require(value > 0 && value <= 100) { "Укажите долю больше 0 и не больше 100%" }
            onSave(percentToFraction(percent))
        } catch (e: IllegalArgumentException) { error = e.message }
    }) { Text("Применить") } }, dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } })
}

@Composable
private fun RetentionDialog(ingredient: NutritionItem, existing: List<NutritionRetention>, onClose: () -> Unit, onSave: (NutritionRetention) -> Unit) {
    var nutrientId by rememberSaveable(ingredient.id) { mutableStateOf(ingredient.nutrients.first().id) }
    var percent by rememberSaveable(ingredient.id) { mutableStateOf(existing.firstOrNull { it.nutrientId == nutrientId }?.let { inputPercent(it.factor) }.orEmpty()) }
    var source by rememberSaveable(ingredient.id) { mutableStateOf(existing.firstOrNull { it.nutrientId == nutrientId }?.source.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onClose, title = { Text("Сохранность при приготовлении") }, text = {
        LazyColumn(Modifier.testTag("nutrition-retention-dialog"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text(ingredient.name) }
            item { ChoiceField("Нутриент", nutrientId, ingredient.nutrients.map { it.id to (NutritionReferences.find(it.id)?.name ?: it.name) }) { id ->
                nutrientId = id
                val old = existing.firstOrNull { it.nutrientId == id }
                percent = old?.let { inputPercent(it.factor) }.orEmpty(); source = old?.source.orEmpty()
            } }
            item { NumberField("Сохранилось, %", percent, { percent = it }, "Например, коэффициент 0,8 соответствует 80%.") }
            item { OutlinedTextField(source, { source = it.take(500) }, label = { Text("Источник коэффициента и способ готовки") }, minLines = 2) }
            item { Text("Не подставляйте предположительный коэффициент. Без него расчёт сохраняет явную отметку приближения.", style = MaterialTheme.typography.bodySmall) }
            error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
        }
    }, confirmButton = { TextButton(onClick = {
        try {
            val value = requiredNumber(percent)
            require(value in 0.0..100.0 && source.isNotBlank()) { "Нужны процент от 0 до 100 и источник коэффициента" }
            onSave(NutritionRetention(ingredient.id, nutrientId, percentToFraction(percent), source.trim()))
        } catch (e: IllegalArgumentException) { error = e.message }
    }) { Text("Применить") } }, dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } })
}

@Composable
internal fun RecipePortionDialog(recipe: NutritionRecipe, onClose: () -> Unit, onSave: suspend (Double) -> Unit) {
    var grams by rememberSaveable(recipe.id) { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = { if (!busy) onClose() }, title = { Text(recipe.name) }, text = { Column {
        Text("Выход всего блюда: ${recipe.yieldGrams?.let(::nf)} г. Состав порции распределяется пропорционально этому выходу.")
        NumberField("Съедено готового блюда, г", grams, { grams = it })
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    } }, confirmButton = { TextButton(onClick = { scope.launch {
        busy = true; error = null
        try {
            val value = requiredNumber(grams)
            NutritionRecipes.itemsForPortion(recipe, value)
            onSave(value)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Не удалось записать порцию" }
        finally { busy = false }
    } }, enabled = !busy) { Text("Создать черновик порции") } }, dismissButton = {
        TextButton(onClick = onClose, enabled = !busy) { Text("Отмена") }
    })
}

private fun encodeFactors(values: List<NutritionRetention>): String = NutritionJson.array(values.map {
    JSONObject().put("itemId", it.itemId).put("nutrientId", it.nutrientId).put("factor", it.factor).put("source", it.source)
}).toString()

private fun decodeFactors(json: String): List<NutritionRetention> = NutritionJson.objects(JSONArray(json)).map {
    NutritionRetention(it.getString("itemId"), it.getString("nutrientId"), it.getDouble("factor"), it.getString("source"))
}
