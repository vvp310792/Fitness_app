package com.fitnessapp.summary.nutrition

import java.math.BigDecimal

/** Explicit user-selected reference completion; never identifies a product or invents missing nutrients. */
object NutritionComposition {
    fun completeFromReference(item: NutritionItem, food: FoodReference): NutritionItem {
        require(item.sourceType == "food") { "Состав БАД уточняется по его упаковке, а не по пищевому справочнику" }
        NutritionValidation.item(item, requirePositive = false)
        require(item.basisUnit in setOf("g", "ml") && food.basisUnit in setOf("g", "ml")) {
            "Для дополнения состава нужна известная масса в граммах или объём в миллилитрах. Штуки и порции нельзя сопоставить автоматически."
        }
        require(item.basisUnit == food.basisUnit) { "Основа не совпадает: граммы и миллилитры без известной плотности не преобразуются" }
        require(food.basisQuantity.isFinite() && food.basisQuantity > 0) { "В справочнике не указана корректная основа состава" }
        require(food.source.isNotBlank() && food.sourceVersion.isNotBlank()) { "У справочного продукта не указан источник или версия" }
        require(food.nutrients.map { it.id }.distinct().size == food.nutrients.size) { "В справочнике один нутриент указан несколько раз" }
        val multiplier = item.basisQuantity / food.basisQuantity
        require(multiplier.isFinite() && multiplier > 0) { "Не удалось пересчитать основу справочного состава" }

        val nutrients = item.nutrients.associateByTo(linkedMapOf()) { it.id }
        var filled = 0
        for (reference in food.nutrients) {
            val current = nutrients[reference.id]
            // Explicit zero is known. Preserve the original measurement and its complete provenance.
            if (current?.amount != null) continue
            val sourceAmount = reference.amount ?: continue
            require(current == null || current.unit == reference.unit) { "Единицы нутриента «${reference.name}» не совпадают; автоматический перевод не выполняется" }
            require(sourceAmount.isFinite() && sourceAmount >= 0) { "Некорректное значение нутриента в справочнике" }
            val amount = sourceAmount * multiplier
            require(amount.isFinite() && amount >= 0 && amount <= 1e10) { "Справочный состав нельзя пересчитать для указанной основы" }
            nutrients[reference.id] = reference.copy(amount = amount, estimated = true,
                source = reference.source.ifBlank { food.source },
                sourceVersion = reference.sourceVersion.ifBlank { food.sourceVersion },
                sourceUrl = reference.sourceUrl.ifBlank { food.sourceUrl })
            filled++
        }
        if (filled == 0) return item
        val note = "Недостающий состав приблизительно дополнен: ${food.name} (${food.source}, ${food.sourceVersion}; ${food.id}). " +
            "Добавлено значений: $filled. Известные значения исходного состава, включая нули, сохранены."
        return item.copy(nutrients = nutrients.values.toList(), notes = appendNote(item.notes, note))
            .also { NutritionValidation.item(it, requirePositive = false) }
    }

    /** Percent is relative to the currently displayed food quantities. Supplements are never scaled. */
    fun scaleFoodPortion(items: List<NutritionItem>, consumedPercent: Double): List<NutritionItem> {
        require(consumedPercent.isFinite() && consumedPercent > 0 && consumedPercent <= 100) { "Укажите съеденную долю больше 0 и не больше 100%" }
        val food = items.filter { it.sourceType == "food" }
        require(food.isNotEmpty()) { "В записи нет еды для изменения доли" }
        food.forEach { NutritionValidation.item(it, requirePositive = true) }
        if (consumedPercent == 100.0) return items
        return items.map { item ->
            if (item.sourceType != "food") item
            else {
                val quantity = item.quantity * (consumedPercent / 100.0)
                require(quantity.isFinite() && quantity > 0) { "Доля слишком мала для расчёта количества" }
                val note = "Съедено ${plain(consumedPercent)}% от указанного количества ${plain(item.quantity)} ${item.basisUnit}; " +
                    "учтено ${plain(quantity)} ${item.basisUnit}."
                item.copy(quantity = quantity, notes = appendNote(item.notes, note)).also { NutritionValidation.item(it) }
            }
        }
    }

    private fun appendNote(existing: String, explanation: String): String {
        val combined = if (existing.isBlank()) explanation else "$existing\n$explanation"
        require(combined.length <= 6000) { "Примечание слишком длинное. Сократите его перед дополнением состава или изменением доли." }
        return combined
    }

    private fun plain(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
}
