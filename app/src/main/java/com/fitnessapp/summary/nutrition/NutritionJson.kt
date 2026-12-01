package com.fitnessapp.summary.nutrition

import org.json.JSONArray
import org.json.JSONObject

/** Wire codec is also the durable snapshot codec. It does not infer absent nutrient quantities. */
object NutritionJson {
    fun nutrient(v: NutrientValue): JSONObject = JSONObject().apply {
        put("id", v.id); put("name", v.name); put("unit", v.unit)
        put("amount", v.amount ?: JSONObject.NULL)
        put("source", v.source); put("sourceVersion", v.sourceVersion)
        put("sourceUrl", v.sourceUrl); put("estimated", v.estimated)
    }

    fun nutrient(j: JSONObject): NutrientValue = NutrientValue(
        id = j.getString("id"), name = j.optString("name", j.getString("id")), unit = j.getString("unit"),
        amount = numberOrNull(j, "amount"), source = string(j, "source"), sourceVersion = string(j, "sourceVersion"),
        sourceUrl = string(j, "sourceUrl"), estimated = j.optBoolean("estimated", false)
    )

    fun item(v: NutritionItem): JSONObject = JSONObject().apply {
        put("id", v.id); put("name", v.name); put("quantity", v.quantity)
        put("basisQuantity", v.basisQuantity); put("basisUnit", v.basisUnit)
        put("nutrients", array(v.nutrients.map(::nutrient)))
        put("sourceType", v.sourceType); put("foodId", v.foodId ?: JSONObject.NULL)
        put("estimated", v.estimated); put("notes", v.notes)
    }

    fun item(j: JSONObject): NutritionItem = NutritionItem(
        id = j.getString("id"), name = j.getString("name"), quantity = requiredNumber(j, "quantity"),
        basisQuantity = requiredNumber(j, "basisQuantity"), basisUnit = j.getString("basisUnit"),
        nutrients = objects(j.optJSONArray("nutrients")).map(::nutrient),
        sourceType = j.optString("sourceType", "food"), foodId = nullableString(j, "foodId"),
        estimated = j.optBoolean("estimated", false), notes = string(j, "notes")
    ).also { NutritionValidation.item(it, requirePositive = false) }

    fun photo(v: NutritionPhoto): JSONObject = JSONObject().apply {
        put("id", v.id); put("mimeType", v.mimeType); put("sha256", v.sha256)
        put("archivePath", v.archivePath ?: JSONObject.NULL); put("archiveStatus", v.archiveStatus)
        // Device paths and URIs must never leave the owner-scoped photo directory.
    }

    fun photo(j: JSONObject): NutritionPhoto = NutritionPhoto(
        id = j.getString("id"), mimeType = j.optString("mimeType", "image/jpeg"),
        sha256 = string(j, "sha256"), archivePath = nullableString(j, "archivePath"),
        archiveStatus = j.optString("archiveStatus", "pending")
    )

    fun meal(v: NutritionMeal): JSONObject = JSONObject().apply {
        put("id", v.id); put("date", v.date); put("time", v.time); put("title", v.title)
        put("text", v.text); put("status", v.status)
        put("items", array(v.items.map(::item))); put("photos", array(v.photos.map(::photo)))
        put("createdAtMillis", v.createdAtMillis); put("updatedAtMillis", v.updatedAtMillis)
        put("recognitionState", v.recognitionState); put("recognitionMessage", v.recognitionMessage)
    }

    fun meal(j: JSONObject, recordId: String = j.getString("id")): NutritionMeal = NutritionMeal(
        id = recordId, date = j.getString("date"), time = j.optString("time", "12:00"),
        title = j.optString("title", "Приём пищи"), text = string(j, "text"), status = j.optString("status", "draft"),
        items = objects(j.optJSONArray("items")).map(::item), photos = objects(j.optJSONArray("photos")).map(::photo),
        createdAtMillis = j.optLong("createdAtMillis", 0), updatedAtMillis = j.optLong("updatedAtMillis", 0),
        recognitionState = j.optString("recognitionState", "none"), recognitionMessage = string(j, "recognitionMessage")
    ).also(NutritionValidation::meal)

    fun day(v: NutritionDay): JSONObject = JSONObject().put("date", v.date).put("complete", v.complete)
    fun day(j: JSONObject): NutritionDay = NutritionDay(j.getString("date"), j.optBoolean("complete", false))

    fun recipe(v: NutritionRecipe): JSONObject = JSONObject().apply {
        put("name", v.name); put("items", array(v.items.map(::item))); put("notes", v.notes)
        v.yieldGrams?.let { put("yieldGrams", it) }
        if (v.edibleFractions.isNotEmpty()) put("edibleFractions", JSONObject(v.edibleFractions))
        if (v.retentionFactors.isNotEmpty()) put("retentionFactors", array(v.retentionFactors.map(::retention)))
        if (v.isTemplate) put("isTemplate", true)
    }
    fun recipe(j: JSONObject, id: String): NutritionRecipe = NutritionRecipe(
        id, j.getString("name"), objects(j.getJSONArray("items")).map(::item), string(j, "notes"),
        yieldGrams = numberOrNull(j, "yieldGrams"),
        edibleFractions = if (j.has("edibleFractions")) j.getJSONObject("edibleFractions").let { values ->
            values.keys().asSequence().associateWith { requiredNumber(values, it) }
        } else emptyMap(),
        retentionFactors = if (j.has("retentionFactors")) objects(j.getJSONArray("retentionFactors")).map(::retention) else emptyList(),
        isTemplate = if (j.has("isTemplate")) {
            j.get("isTemplate") as? Boolean ?: throw IllegalArgumentException("isTemplate должен быть логическим значением")
        } else false
    ).also { NutritionValidation.recipe(it) }

    fun retention(v: NutritionRetention): JSONObject = JSONObject().put("itemId", v.itemId)
        .put("nutrientId", v.nutrientId).put("factor", v.factor).put("source", v.source)
    fun retention(j: JSONObject): NutritionRetention = NutritionRetention(j.getString("itemId"), j.getString("nutrientId"),
        requiredNumber(j, "factor"), j.getString("source"))

    fun profile(v: NutritionProfile): JSONObject = JSONObject().apply {
        put("energyKcal", v.energyKcal ?: JSONObject.NULL); put("proteinG", v.proteinG ?: JSONObject.NULL)
        put("fatG", v.fatG ?: JSONObject.NULL); put("carbohydrateG", v.carbohydrateG ?: JSONObject.NULL)
        put("fiberG", v.fiberG ?: JSONObject.NULL); put("referenceProfile", v.referenceProfile)
        put("goal", v.goal); put("energyAdjustmentKcal", v.energyAdjustmentKcal)
        put("nutrientTargets", JSONObject(v.nutrientTargets))
        v.adaptivePolicy?.let { put("adaptivePolicy", NutritionAdaptiveJson.policy(it)) }
    }
    fun profile(j: JSONObject): NutritionProfile = NutritionProfile(
        energyKcal = numberOrNull(j, "energyKcal"), proteinG = numberOrNull(j, "proteinG"),
        fatG = numberOrNull(j, "fatG"), carbohydrateG = numberOrNull(j, "carbohydrateG"),
        fiberG = numberOrNull(j, "fiberG"), referenceProfile = j.optString("referenceProfile", "none"),
        goal = j.optString("goal", "maintain"), energyAdjustmentKcal = numberOrNull(j, "energyAdjustmentKcal") ?: 0.0,
        nutrientTargets = j.optJSONObject("nutrientTargets")?.let { n -> n.keys().asSequence().associateWith { requiredNumber(n, it) } } ?: emptyMap(),
        adaptivePolicy = if (!j.has("adaptivePolicy") || j.isNull("adaptivePolicy")) null else NutritionAdaptiveJson.policy(j.getJSONObject("adaptivePolicy"))
    ).also(NutritionValidation::profile)

    fun food(j: JSONObject): FoodReference = FoodReference(
        id = j.getString("id"), name = j.getString("name"), source = j.getString("source"),
        sourceVersion = j.getString("sourceVersion"), sourceUrl = string(j, "sourceUrl"), license = string(j, "license"),
        basisQuantity = numberOrNull(j, "basisQuantity") ?: 100.0, basisUnit = j.optString("basisUnit", "g"),
        nutrients = objects(j.optJSONArray("nutrients")).map(::nutrient)
    )
    fun food(v: FoodReference): JSONObject = JSONObject().apply {
        put("id", v.id); put("name", v.name); put("source", v.source); put("sourceVersion", v.sourceVersion)
        put("sourceUrl", v.sourceUrl); put("license", v.license)
        put("basisQuantity", v.basisQuantity); put("basisUnit", v.basisUnit)
        put("nutrients", array(v.nutrients.map(::nutrient)))
    }

    fun objects(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).map { a.getJSONObject(it) }
    fun array(values: List<JSONObject>): JSONArray = JSONArray().apply { values.forEach(::put) }
    fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }
    fun string(j: JSONObject, key: String): String = nullableString(j, key) ?: ""
    fun nullableString(j: JSONObject, key: String): String? = if (!j.has(key) || j.isNull(key)) null else j.getString(key)
    fun numberOrNull(j: JSONObject, key: String): Double? {
        if (!j.has(key) || j.isNull(key)) return null
        val number = j.get(key) as? Number ?: throw IllegalArgumentException("$key должен быть числом")
        return number.toDouble().also { require(it.isFinite()) }
    }
    private fun requiredNumber(j: JSONObject, key: String): Double = numberOrNull(j, key)
        ?: throw IllegalArgumentException("Отсутствует $key")
}
