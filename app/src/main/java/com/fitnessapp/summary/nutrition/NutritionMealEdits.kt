package com.fitnessapp.summary.nutrition

import org.json.JSONObject

/** Only the archive receipt is housekeeping. Portions, composition, photo identities and recognition remain edits. */
internal object NutritionMealEdits {
    fun nextGeneration(current: NutritionRecord?, kind: String, id: String, json: String, deleted: Boolean = false): Long {
        if (current == null) return 1
        require(current.kind == kind && current.id == id)
        val archiveOnly = current.deleted == deleted && sameContentExceptArchive(kind, id, current.payloadJson, json)
        return current.editGeneration + if (archiveOnly) 0 else 1
    }

    fun sameContentExceptArchive(kind: String, id: String, beforeJson: String, afterJson: String): Boolean {
        if (kind != "meal") return false
        return runCatching {
            withoutArchive(NutritionJson.meal(JSONObject(beforeJson), id)) ==
                withoutArchive(NutritionJson.meal(JSONObject(afterJson), id))
        }.getOrDefault(false)
    }

    /** Keep exactly the user's photo selection; refresh receipts only for an identical original. */
    fun mergeArchive(edited: NutritionMeal, current: NutritionMeal): NutritionMeal {
        require(edited.id == current.id)
        val receipts = current.photos.associateBy { it.id to it.sha256 }
        return edited.copy(photos = edited.photos.map { photo ->
            val currentPhoto = receipts[photo.id to photo.sha256]
            if (currentPhoto == null) photo
            else photo.copy(archivePath = currentPhoto.archivePath, archiveStatus = currentPhoto.archiveStatus)
        })
    }

    private fun withoutArchive(meal: NutritionMeal): NutritionMeal = meal.copy(
        photos = meal.photos.map { it.copy(archivePath = null, archiveStatus = "pending") }
    )
}
