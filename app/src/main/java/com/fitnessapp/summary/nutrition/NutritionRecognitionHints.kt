package com.fitnessapp.summary.nutrition

import org.json.JSONArray
import org.json.JSONObject

/** Remembered names aid identification; historical amounts and nutrient values never become a new estimate. */
internal object NutritionRecognitionHints {
    fun forRequest(text: String, recipes: List<NutritionRecipe>): JSONObject {
        val prioritized = matching(text, recipes) + recipes.asReversed()
        val known = JSONArray()
        for (recipe in prioritized.distinctBy { it.id }.take(30)) {
            val entry = JSONObject().put("id", recipe.id).put("name", recipe.name.take(150))
                .put("ingredients", JSONArray(recipe.items.take(8).map { it.name.take(100) }))
            known.put(entry)
            // Character limits alone are insufficient for Cyrillic or supplementary Unicode text.
            if (known.toString().toByteArray(Charsets.UTF_8).size > 32 * 1024) {
                known.remove(known.length() - 1)
                break
            }
        }
        return JSONObject().put("knownDishes", known)
    }

    fun matching(text: String, recipes: List<NutritionRecipe>): List<NutritionRecipe> {
        val terms = words(text)
        if (terms.isEmpty()) return emptyList()
        return recipes.map { recipe ->
            val title = words(recipe.name)
            val overlap = if (title.isEmpty()) 0.0 else title.intersect(terms).size.toDouble() / title.size
            recipe to overlap
        }.filter { it.second >= 0.6 }.sortedByDescending { it.second }.map { it.first }
    }

    private fun words(value: String): Set<String> = value.lowercase().replace('ё', 'е')
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.length >= 3 }.toSet()
}
