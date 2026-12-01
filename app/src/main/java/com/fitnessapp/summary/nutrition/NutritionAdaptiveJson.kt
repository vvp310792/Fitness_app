package com.fitnessapp.summary.nutrition

import org.json.JSONObject

/** Wire snapshots contain no owner tokens, device paths or hidden defaults. */
object NutritionAdaptiveJson {
    private val policyKeys = setOf("enabled", "trendMinKgPerWeek", "trendMaxKgPerWeek", "stepKcal", "lowerAdjustmentKcal", "upperAdjustmentKcal", "reviewIntervalDays")
    private val evidenceKeys = setOf("windowStart", "windowEnd", "registeredEnergyDays", "completeIntakeDays", "estimatedIntakeDays", "meanIntakeKcal",
        "weightStartKg", "weightEndKg", "weightElapsedDays", "weightTrendKgPerWeek", "weightStartDays", "weightEndDays", "weightSource",
        "trainingEpisodes", "trainingKnownDurationEpisodes", "trainingDays", "trainingSecondsFirstWeek", "trainingSecondsLastWeek",
        "trainingEpisodesFirstWeek", "trainingEpisodesLastWeek")
    private val decisionKeys = setOf("date", "createdAtMillis", "algorithmVersion", "goal", "policy", "previousAdjustmentKcal", "nextAdjustmentKcal",
        "baselineKcal", "previousTargetKcal", "nextTargetKcal", "inputFingerprint", "trainingCoverageConfirmed", "evidence")
    private fun checked(j: JSONObject, allowed: Set<String>): JSONObject = j.also {
        require(j.keys().asSequence().all { it in allowed }) { "Снимок адаптации содержит неподдерживаемые поля; исходная запись сохранена." }
    }

    fun policy(p: NutritionAdaptivePolicy): JSONObject = JSONObject().apply {
        put("enabled", p.enabled)
        p.trendMinKgPerWeek?.let { put("trendMinKgPerWeek", it) }
        p.trendMaxKgPerWeek?.let { put("trendMaxKgPerWeek", it) }
        p.stepKcal?.let { put("stepKcal", it) }
        p.lowerAdjustmentKcal?.let { put("lowerAdjustmentKcal", it) }
        p.upperAdjustmentKcal?.let { put("upperAdjustmentKcal", it) }
        p.reviewIntervalDays?.let { put("reviewIntervalDays", it) }
    }

    fun policy(value: JSONObject): NutritionAdaptivePolicy {
        val j = checked(value, policyKeys)
        return NutritionAdaptivePolicy(
        enabled = if (j.has("enabled")) boolean(j, "enabled") else false,
        trendMinKgPerWeek = NutritionJson.numberOrNull(j, "trendMinKgPerWeek"),
        trendMaxKgPerWeek = NutritionJson.numberOrNull(j, "trendMaxKgPerWeek"),
        stepKcal = NutritionJson.numberOrNull(j, "stepKcal"),
        lowerAdjustmentKcal = NutritionJson.numberOrNull(j, "lowerAdjustmentKcal"),
        upperAdjustmentKcal = NutritionJson.numberOrNull(j, "upperAdjustmentKcal"),
        reviewIntervalDays = if (!j.has("reviewIntervalDays") || j.isNull("reviewIntervalDays")) null else integer(j, "reviewIntervalDays")
        ).also { NutritionAdaptiveValidation.policy(it) }
    }

    fun evidence(e: NutritionAdaptiveEvidence): JSONObject = JSONObject().apply {
        put("windowStart", e.windowStart); put("windowEnd", e.windowEnd)
        put("registeredEnergyDays", e.registeredEnergyDays); put("completeIntakeDays", e.completeIntakeDays)
        put("estimatedIntakeDays", e.estimatedIntakeDays); put("meanIntakeKcal", e.meanIntakeKcal)
        put("weightStartKg", e.weightStartKg); put("weightEndKg", e.weightEndKg); put("weightElapsedDays", e.weightElapsedDays)
        put("weightTrendKgPerWeek", e.weightTrendKgPerWeek); put("weightStartDays", e.weightStartDays); put("weightEndDays", e.weightEndDays)
        put("weightSource", e.weightSource); put("trainingEpisodes", e.trainingEpisodes)
        put("trainingKnownDurationEpisodes", e.trainingKnownDurationEpisodes); put("trainingDays", e.trainingDays)
        put("trainingSecondsFirstWeek", e.trainingSecondsFirstWeek); put("trainingSecondsLastWeek", e.trainingSecondsLastWeek)
        put("trainingEpisodesFirstWeek", e.trainingEpisodesFirstWeek); put("trainingEpisodesLastWeek", e.trainingEpisodesLastWeek)
    }

    fun evidence(value: JSONObject): NutritionAdaptiveEvidence {
        val j = checked(value, evidenceKeys)
        return NutritionAdaptiveEvidence(j.getString("windowStart"), j.getString("windowEnd"),
        integer(j, "registeredEnergyDays"), integer(j, "completeIntakeDays"), integer(j, "estimatedIntakeDays"), number(j, "meanIntakeKcal"),
        number(j, "weightStartKg"), number(j, "weightEndKg"), number(j, "weightElapsedDays"), number(j, "weightTrendKgPerWeek"),
        integer(j, "weightStartDays"), integer(j, "weightEndDays"), j.getString("weightSource"), integer(j, "trainingEpisodes"),
        integer(j, "trainingKnownDurationEpisodes"), integer(j, "trainingDays"), number(j, "trainingSecondsFirstWeek"), number(j, "trainingSecondsLastWeek"),
        integer(j, "trainingEpisodesFirstWeek"), integer(j, "trainingEpisodesLastWeek"))
    }

    fun decision(d: NutritionTargetDecision): JSONObject = JSONObject().apply {
        put("date", d.date); put("createdAtMillis", d.createdAtMillis); put("algorithmVersion", d.algorithmVersion)
        put("goal", d.goal); put("policy", policy(d.policy)); put("previousAdjustmentKcal", d.previousAdjustmentKcal)
        put("nextAdjustmentKcal", d.nextAdjustmentKcal); put("baselineKcal", d.baselineKcal)
        put("previousTargetKcal", d.previousTargetKcal); put("nextTargetKcal", d.nextTargetKcal)
        put("inputFingerprint", d.inputFingerprint); put("trainingCoverageConfirmed", d.trainingCoverageConfirmed)
        put("evidence", evidence(d.evidence))
    }

    fun decision(value: JSONObject, id: String): NutritionTargetDecision {
        val j = checked(value, decisionKeys)
        return NutritionTargetDecision(id, j.getString("date"), long(j, "createdAtMillis"),
        j.getString("algorithmVersion"), j.getString("goal"), policy(j.getJSONObject("policy")),
        number(j, "previousAdjustmentKcal"), number(j, "nextAdjustmentKcal"), number(j, "baselineKcal"), number(j, "previousTargetKcal"),
        number(j, "nextTargetKcal"), j.getString("inputFingerprint"), boolean(j, "trainingCoverageConfirmed"), evidence(j.getJSONObject("evidence")))
        .also { NutritionAdaptiveValidation.decision(it) }
    }

    private fun number(j: JSONObject, key: String): Double = requireNotNull(NutritionJson.numberOrNull(j, key)) { "Отсутствует $key" }
    private fun boolean(j: JSONObject, key: String): Boolean = j.get(key) as? Boolean ?: throw IllegalArgumentException("$key должен быть логическим значением")
    private fun long(j: JSONObject, key: String): Long {
        val n = j.get(key)
        require(n is Int || n is Long) { "$key должен быть целым числом" }
        return (n as Number).toLong()
    }
    private fun integer(j: JSONObject, key: String): Int = long(j, key).also { require(it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) }.toInt()
}
