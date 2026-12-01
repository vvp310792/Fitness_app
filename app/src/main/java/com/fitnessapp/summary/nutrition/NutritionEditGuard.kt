package com.fitnessapp.summary.nutrition

/** Compare-and-set inside the Room transaction protects a visible editor from late background work. */
internal object NutritionEditGuard {
    fun requireCurrent(owner: String, meal: NutritionMeal, current: NutritionRecord?) {
        requireCurrent(owner, "meal", meal.id, meal.localVersion, meal.localOwnerId, current)
    }

    fun requireCurrent(owner: String, recipe: NutritionRecipe, current: NutritionRecord?) {
        requireCurrent(owner, "recipe", recipe.id, recipe.localVersion, recipe.localOwnerId, current)
    }

    fun requireCurrent(owner: String, profile: NutritionProfile, current: NutritionRecord?) {
        requireCurrent(owner, "profile", "default", profile.localVersion, profile.localOwnerId, current)
    }

    private fun requireCurrent(owner: String, kind: String, id: String, version: Long, localOwner: String?, current: NutritionRecord?) {
        if ((localOwner != null && localOwner != owner) || (current != null && current.ownerId != owner)) {
            throw NutritionFailure("owner_changed", "Аккаунт изменился. Откройте запись в исходном аккаунте.")
        }
        if (current == null) {
            if (version != 0L) throw changed()
        } else if (current.deleted || localOwner != owner || current.editGeneration != version || current.kind != kind || current.id != id) {
            throw changed()
        }
    }

    private fun changed() = NutritionFailure("local_changed",
        "Запись обновилась в фоне. Ваши исправления остались в редакторе; откройте свежую версию и перенесите нужные изменения.")
}
