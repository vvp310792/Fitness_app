package com.fitnessapp.summary.nutrition

import java.math.BigDecimal

/** Deterministic allocation of a measured cooked yield; no density or undocumented retention conversions. */
object NutritionRecipes {
    internal fun normalizedName(value: String): String = value.trim().lowercase().replace(Regex("\\s+"), " ")

    internal fun portionText(cookedGrams: Double, yieldGrams: Double): String =
        "Съедено готового блюда: ${plain(cookedGrams)} г; выход всего рецепта: ${plain(yieldGrams)} г; " +
            "ингредиенты ниже приведены в исходных единицах пропорционально порции."

    fun itemsForPortion(recipe: NutritionRecipe, cookedGrams: Double): List<NutritionItem> {
        NutritionValidation.recipe(recipe)
        val cookedYield = requireNotNull(recipe.yieldGrams) { "Сначала укажите измеренный выход готового блюда в граммах" }
        require(cookedGrams.isFinite() && cookedGrams > 0 && cookedGrams <= cookedYield) { "Масса съеденной порции должна быть больше 0 и не превышать готовый выход" }
        val fraction = cookedGrams / cookedYield
        require(fraction.isFinite() && fraction > 0) { "Порция слишком мала для расчёта" }
        val retentionByItem = recipe.retentionFactors.groupBy { it.itemId }
        return recipe.items.map { ingredient ->
            val edible = recipe.edibleFractions[ingredient.id] ?: 1.0
            val quantity = ingredient.quantity * edible * fraction
            require(quantity.isFinite() && quantity > 0) { "Количество ингредиента «${ingredient.name}» после расчёта слишком мало" }
            val factors = retentionByItem[ingredient.id].orEmpty().associateBy { it.nutrientId }
            val nutrients = ingredient.nutrients.map { nutrient ->
                val retention = factors[nutrient.id]?.factor
                nutrient.copy(amount = nutrient.amount?.let { amount -> if (retention == null) amount else amount * retention }, estimated = true)
            }
            val explanation = buildString {
                append("Рецепт: готовый выход ${plain(cookedYield)} г; съедено ${plain(cookedGrams)} г (${plain(fraction * 100)}% выхода). ")
                append("Съедобная доля ингредиента: ${plain(edible)}; исходное количество ${plain(ingredient.quantity)} ${ingredient.basisUnit}; ")
                append("в порции учтено ${plain(quantity)} ${ingredient.basisUnit}. Распределение по готовой массе приблизительное.")
                if (factors.isNotEmpty()) {
                    factors.values.groupBy { it.source }.forEach { (source, values) ->
                        append("\nКоэффициенты сохранности (источник: $source): ")
                        append(values.joinToString("; ") { "${it.nutrientId} × ${plain(it.factor)}" })
                        append('.')
                    }
                }
                if (ingredient.nutrients.any { it.id !in factors }) {
                    append("\nДля остальных нутриентов коэффициенты сохранности не заданы: исходные числа использованы как приближение.")
                }
                if (ingredient.nutrients.isEmpty() || ingredient.nutrients.any { it.amount == null }) {
                    append("\nОтсутствующий состав остаётся неизвестным; расчёт не заменяет его нулями.")
                }
            }
            val notes = if (ingredient.notes.isBlank()) explanation else "${ingredient.notes}\n$explanation"
            require(notes.length <= 6000) { "Слишком длинные примечания и источники для ингредиента «${ingredient.name}». Сократите их без удаления нужного обоснования." }
            ingredient.copy(quantity = quantity, nutrients = nutrients, estimated = true, notes = notes)
                .also { NutritionValidation.item(it) }
        }
    }

    private fun plain(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
}
