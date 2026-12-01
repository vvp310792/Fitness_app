package com.fitnessapp.summary.nutrition

import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

/** A quantity reported by a named source. Missing is null; measured zero remains zero. */
data class NutrientValue(
    val id: String,
    val name: String,
    val unit: String,
    val amount: Double?,
    val source: String = "",
    val sourceVersion: String = "",
    val sourceUrl: String = "",
    val estimated: Boolean = false
)

/** Nutrients refer to basisQuantity of basisUnit, never implicitly to a photographed portion. */
data class NutritionItem(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val quantity: Double = 100.0,
    val basisQuantity: Double = 100.0,
    val basisUnit: String = "g",
    val nutrients: List<NutrientValue> = emptyList(),
    val sourceType: String = "food",
    val foodId: String? = null,
    val estimated: Boolean = false,
    val notes: String = ""
) {
    val multiplier: Double get() = quantity / basisQuantity
}

/** The file itself is app-private. Only this reference is synced to the diary API. */
data class NutritionPhoto(
    val id: String = UUID.randomUUID().toString(),
    val mimeType: String = "image/jpeg",
    val sha256: String = "",
    val fileName: String = "",
    val archivePath: String? = null,
    val archiveStatus: String = "pending"
)

data class NutritionMeal(
    val id: String = UUID.randomUUID().toString(),
    val date: String = LocalDate.now().toString(),
    val time: String = LocalTime.now().withSecond(0).withNano(0).toString(),
    val title: String = "Приём пищи",
    val text: String = "",
    val status: String = "draft",
    val items: List<NutritionItem> = emptyList(),
    val photos: List<NutritionPhoto> = emptyList(),
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis(),
    val recognitionState: String = "none",
    val recognitionMessage: String = "",
    /** Runtime edit token; never included in wire JSON or copied to another owner. */
    val localVersion: Long = 0,
    val localOwnerId: String? = null
)

data class NutritionDay(val date: String, val complete: Boolean = false)

data class NutritionRetention(
    val itemId: String,
    val nutrientId: String,
    val factor: Double,
    val source: String
)

data class NutritionRecipe(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val items: List<NutritionItem>,
    val notes: String = "",
    val yieldGrams: Double? = null,
    val edibleFractions: Map<String, Double> = emptyMap(),
    val retentionFactors: List<NutritionRetention> = emptyList(),
    val isTemplate: Boolean = false,
    /** Owner-bound editor token, never serialized into the recipe snapshot. */
    val localVersion: Long = 0,
    val localOwnerId: String? = null
) { val title: String get() = name }

data class NutritionProfile(
    val energyKcal: Double? = null,
    val proteinG: Double? = null,
    val fatG: Double? = null,
    val carbohydrateG: Double? = null,
    val fiberG: Double? = null,
    val referenceProfile: String = "none",
    val goal: String = "maintain",
    val energyAdjustmentKcal: Double = 0.0,
    val nutrientTargets: Map<String, Double> = emptyMap(),
    val adaptivePolicy: NutritionAdaptivePolicy? = null,
    /** Runtime owner/version token; never serialized. */
    val localVersion: Long = 0,
    val localOwnerId: String? = null
)

data class FoodReference(
    val id: String,
    val name: String,
    val source: String,
    val sourceVersion: String,
    val sourceUrl: String,
    val license: String,
    val basisQuantity: Double = 100.0,
    val basisUnit: String = "g",
    val nutrients: List<NutrientValue> = emptyList()
) {
    val description: String get() = name
    fun toItem(quantity: Double = 100.0): NutritionItem = NutritionItem(
        name = name, quantity = quantity, basisQuantity = basisQuantity,
        basisUnit = basisUnit, nutrients = nutrients, foodId = id
    )
}

data class NutritionConflict(val kind: String, val id: String, val title: String)

data class NutritionSyncState(
    val ownerId: String = "local",
    val running: Boolean = false,
    val pending: Int = 0,
    val lastSuccessMillis: Long? = null,
    val notice: String = "",
    val error: String? = null
)

class NutritionFailure(val code: String, message: String, val retryable: Boolean = false) : Exception(message)

/** Shared validation for edits, imports and server replies. */
object NutritionValidation {
    fun meal(meal: NutritionMeal): NutritionMeal {
        require(meal.id.isNotBlank() && meal.id.length <= 128) { "Нет идентификатора записи" }
        LocalDate.parse(meal.date)
        LocalTime.parse(meal.time)
        require(meal.time.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))) { "Укажите время в формате ЧЧ:ММ" }
        require(meal.status in setOf("draft", "confirmed")) { "Некорректный статус записи" }
        require(meal.title.length <= 300 && meal.text.length <= 12000)
        require(meal.recognitionState.length <= 80 && meal.recognitionMessage.length <= 4000)
        require(meal.items.size <= 100 && meal.photos.size <= 8)
        require(meal.items.map { it.id }.distinct().size == meal.items.size) { "Повторяющийся ингредиент" }
        require(meal.photos.map { it.id }.distinct().size == meal.photos.size) { "Повторяющаяся фотография" }
        meal.photos.forEach { photo ->
            require(photo.id.matches(Regex("[a-zA-Z0-9_-]{1,128}"))) { "Некорректный идентификатор фотографии" }
            require(photo.mimeType in setOf("image/jpeg", "image/png", "image/webp"))
            require(photo.sha256.isEmpty() || photo.sha256.matches(Regex("[a-f0-9]{64}")))
            require(photo.archiveStatus in setOf("local", "pending", "archived", "failed"))
            require(photo.archivePath == null || (photo.archivePath.length <= 2048 && '\u0000' !in photo.archivePath))
        }
        meal.items.forEach { item(it, requirePositive = meal.status == "confirmed") }
        if (meal.status == "confirmed") require(meal.items.isNotEmpty()) { "Добавьте состав перед сохранением" }
        return meal
    }

    fun item(item: NutritionItem, requirePositive: Boolean = true): NutritionItem {
        require(item.id.isNotBlank() && item.id.length <= 128)
        require(item.name.isNotBlank() && item.name.length <= 500) { "Укажите продукт" }
        require(item.quantity.isFinite() && item.quantity >= 0 && item.quantity <= 100000 &&
            (!requirePositive || item.quantity > 0)) { "Проверьте количество" }
        require(item.basisQuantity.isFinite() && item.basisQuantity > 0 && item.basisQuantity <= 100000)
        require(item.basisUnit in setOf("g", "ml", "unit")) { "Неизвестная единица порции" }
        require(item.sourceType in setOf("food", "supplement"))
        require(item.notes.length <= 6000)
        require(item.nutrients.size <= 600)
        require(item.nutrients.map { it.id }.distinct().size == item.nutrients.size) { "Нутриент указан дважды" }
        item.nutrients.forEach { n ->
            require(n.id.isNotBlank() && n.id.length <= 100 && n.unit.isNotBlank() && n.unit.length <= 40)
            require(n.amount == null || (n.amount.isFinite() && n.amount >= 0 && n.amount <= 1e10)) { "Некорректное значение нутриента" }
        }
        return item
    }

    fun profile(profile: NutritionProfile): NutritionProfile {
        require(profile.referenceProfile in setOf("none", "adult_male", "adult_female"))
        require(profile.goal in setOf("maintain", "lose", "gain"))
        require(profile.energyAdjustmentKcal.isFinite() && profile.energyAdjustmentKcal in -1500.0..1500.0)
        listOf(profile.energyKcal to 20000.0, profile.proteinG to 2000.0, profile.fatG to 2000.0,
            profile.carbohydrateG to 10000.0, profile.fiberG to 1000.0).forEach { (value, maximum) ->
            require(value == null || (value.isFinite() && value > 0 && value <= maximum)) { "Проверьте целевое значение" }
        }
        require(profile.nutrientTargets.size <= 600)
        profile.nutrientTargets.forEach { (id, value) ->
            require(id.matches(Regex("[a-zA-Z0-9_:-]{1,100}")) && value.isFinite() && value > 0 && value <= 1e10)
        }
        profile.adaptivePolicy?.let { NutritionAdaptiveValidation.policy(it, profile.goal, profile.energyAdjustmentKcal) }
        return profile
    }

    fun recipe(recipe: NutritionRecipe): NutritionRecipe {
        require(recipe.id.isNotBlank() && recipe.id.length <= 128)
        require(recipe.name.isNotBlank() && recipe.name.length <= 500)
        require(recipe.notes.length <= 8000 && recipe.items.size in 1..100)
        require(recipe.items.map { it.id }.distinct().size == recipe.items.size)
        recipe.items.forEach { item(it) }
        if (recipe.yieldGrams == null) {
            require(recipe.edibleFractions.isEmpty() && recipe.retentionFactors.isEmpty()) {
                "Сначала укажите измеренный выход готового блюда в граммах"
            }
        } else {
            require(recipe.yieldGrams.isFinite() && recipe.yieldGrams > 0 && recipe.yieldGrams <= 100000) {
                "Укажите измеренный выход готового блюда больше 0 и не больше 100000 г"
            }
            require(recipe.items.all { it.sourceType == "food" }) { "БАД нельзя включать в расчёт приготовленного рецепта" }
        }
        val ingredients = recipe.items.associateBy { it.id }
        recipe.edibleFractions.forEach { (id, fraction) ->
            require(id in ingredients) { "Съедобная доля ссылается на отсутствующий ингредиент" }
            require(fraction.isFinite() && fraction > 0 && fraction <= 1) { "Съедобная доля должна быть больше 0 и не больше 1" }
        }
        require(recipe.retentionFactors.map { it.itemId to it.nutrientId }.distinct().size == recipe.retentionFactors.size) {
            "Коэффициент сохранности одного нутриента указан дважды"
        }
        require(recipe.retentionFactors.size <= 600) { "В одном рецепте допускается не больше 600 коэффициентов сохранности" }
        recipe.retentionFactors.forEach { retention ->
            val ingredient = requireNotNull(ingredients[retention.itemId]) { "Коэффициент сохранности ссылается на отсутствующий ингредиент" }
            require(ingredient.nutrients.any { it.id == retention.nutrientId }) { "Нутриент для коэффициента сохранности отсутствует в ингредиенте" }
            require(retention.factor.isFinite() && retention.factor in 0.0..1.0) { "Коэффициент сохранности должен быть от 0 до 1" }
            require(retention.source.isNotBlank() && retention.source.length <= 500) { "Укажите источник коэффициента сохранности, не больше 500 символов" }
        }
        return recipe
    }
}
