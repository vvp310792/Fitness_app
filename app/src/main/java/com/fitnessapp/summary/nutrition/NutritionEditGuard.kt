package com.fitnessapp.summary.nutrition

/** Compare-and-set inside the Room transaction protects a visible editor from late background work. */
internal object NutritionEditGuard {
    fun requireCurrent(owner: String, meal: NutritionMeal, current: NutritionRecord?) {
        if ((meal.localOwnerId != null && meal.localOwnerId != owner) || (current != null && current.ownerId != owner)) {
            throw NutritionFailure("owner_changed", "Аккаунт изменился. Откройте запись в исходном аккаунте.")
        }
        if (current == null) {
            if (meal.localVersion != 0L) throw changed()
        } else if (current.deleted || meal.localOwnerId != owner || current.localGeneration != meal.localVersion) {
            throw changed()
        }
    }

    private fun changed() = NutritionFailure("local_changed",
        "Запись обновилась в фоне. Ваши исправления остались в редакторе; откройте свежую версию и перенесите нужные изменения.")
}
