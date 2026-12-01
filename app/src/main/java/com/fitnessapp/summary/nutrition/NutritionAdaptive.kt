package com.fitnessapp.summary.nutrition

import java.math.BigDecimal
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import org.json.JSONArray
import org.json.JSONObject

/** All policy numbers are supplied by the user. There is deliberately no clinical preset. */
data class NutritionAdaptivePolicy(
    val enabled: Boolean = false,
    val trendMinKgPerWeek: Double? = null,
    val trendMaxKgPerWeek: Double? = null,
    val stepKcal: Double? = null,
    val lowerAdjustmentKcal: Double? = null,
    val upperAdjustmentKcal: Double? = null,
    val reviewIntervalDays: Int? = null
)

data class NutritionAdaptiveEvidence(
    val windowStart: String,
    val windowEnd: String,
    val registeredEnergyDays: Int,
    val completeIntakeDays: Int,
    val estimatedIntakeDays: Int,
    val meanIntakeKcal: Double,
    val weightStartKg: Double,
    val weightEndKg: Double,
    val weightElapsedDays: Double,
    val weightTrendKgPerWeek: Double,
    val weightStartDays: Int,
    val weightEndDays: Int,
    val weightSource: String,
    val trainingEpisodes: Int,
    val trainingKnownDurationEpisodes: Int,
    val trainingDays: Int,
    val trainingSecondsFirstWeek: Double,
    val trainingSecondsLastWeek: Double,
    val trainingEpisodesFirstWeek: Int,
    val trainingEpisodesLastWeek: Int
)

/** A confirmed local decision, synced independently of the current mutable profile. */
data class NutritionTargetDecision(
    val id: String,
    val date: String,
    val createdAtMillis: Long,
    val algorithmVersion: String = "adaptive-v1",
    val goal: String,
    val policy: NutritionAdaptivePolicy,
    val previousAdjustmentKcal: Double,
    val nextAdjustmentKcal: Double,
    val baselineKcal: Double,
    val previousTargetKcal: Double,
    val nextTargetKcal: Double,
    val inputFingerprint: String,
    val trainingCoverageConfirmed: Boolean,
    val evidence: NutritionAdaptiveEvidence
)

data class NutritionEnergyObservation(val day: Long, val totalKcal: Double)
data class NutritionWeightObservation(val day: Long, val kilograms: Double, val source: String)
data class NutritionTrainingObservation(val id: String, val day: Long, val sport: String, val seconds: Double?, val ambiguous: Boolean)
data class NutritionAdaptiveFitness(
    val ownerId: String,
    val expenditure: List<NutritionEnergyObservation>,
    val weights: List<NutritionWeightObservation>,
    val training: List<NutritionTrainingObservation>,
    val canonicalReady: Boolean
)

data class NutritionAdaptiveFacts(
    val windowStart: String, val windowEnd: String,
    val energyDays: Int, val intakeDays: Int, val estimatedDays: Int,
    val weightDaysFirst: Int, val weightDaysLast: Int,
    val rateKgPerWeek: Double?, val elapsedWeightDays: Double?,
    val episodeCount: Int, val knownDurationCount: Int, val trainingDays: Int,
    val firstWeekHours: Double, val lastWeekHours: Double,
    val firstWeekEpisodes: Int, val lastWeekEpisodes: Int,
    val ambiguousEpisodes: Int
)

data class NutritionAdaptiveProposal(
    val ownerId: String,
    val profileSnapshot: NutritionProfile,
    val decision: NutritionTargetDecision
)

data class NutritionAdaptiveReview(
    val fingerprint: String,
    val facts: NutritionAdaptiveFacts,
    val reasons: List<String>,
    val withinRange: Boolean,
    val proposal: NutritionAdaptiveProposal?
)

object NutritionAdaptiveValidation {
    fun policy(p: NutritionAdaptivePolicy, goal: String? = null, adjustment: Double? = null) {
        listOf(p.trendMinKgPerWeek, p.trendMaxKgPerWeek, p.stepKcal, p.lowerAdjustmentKcal, p.upperAdjustmentKcal)
            .forEach { require(it == null || it.isFinite()) { "Параметры правила должны быть конечными числами" } }
        require(p.stepKcal == null || p.stepKcal > 0 && p.stepKcal <= 3000) { "Шаг должен быть больше 0 и не больше 3000 ккал" }
        listOf(p.lowerAdjustmentKcal, p.upperAdjustmentKcal).forEach {
            require(it == null || it in -1500.0..1500.0) { "Границы поправки должны быть в поддерживаемом диапазоне −1500…1500 ккал" }
        }
        require(p.reviewIntervalDays == null || p.reviewIntervalDays in 1..365) { "Интервал пересмотра: от 1 до 365 дней" }
        require(p.trendMinKgPerWeek == null || p.trendMaxKgPerWeek == null || p.trendMinKgPerWeek <= p.trendMaxKgPerWeek) { "Нижняя граница тренда больше верхней" }
        require(p.lowerAdjustmentKcal == null || p.upperAdjustmentKcal == null || p.lowerAdjustmentKcal <= p.upperAdjustmentKcal) { "Нижняя граница поправки больше верхней" }
        if (!p.enabled) return
        require(listOf(p.trendMinKgPerWeek, p.trendMaxKgPerWeek, p.stepKcal, p.lowerAdjustmentKcal, p.upperAdjustmentKcal).all { it != null } && p.reviewIntervalDays != null) {
            "Для включения адаптации задайте все параметры правила; все числа выбираете вы"
        }
        if (goal != null) require(when (goal) {
            "maintain" -> p.trendMinKgPerWeek!! <= 0 && p.trendMaxKgPerWeek!! >= 0
            "lose" -> p.trendMaxKgPerWeek!! < 0
            "gain" -> p.trendMinKgPerWeek!! > 0
            else -> false
        }) { "Диапазон тренда должен соответствовать выбранному направлению: снижение — отрицательный, набор — положительный, поддержание — включает ноль" }
        if (adjustment != null) require(adjustment in p.lowerAdjustmentKcal!!..p.upperAdjustmentKcal!!) { "Текущая поправка находится вне выбранных границ" }
    }

    fun decision(d: NutritionTargetDecision): NutritionTargetDecision {
        UUID.fromString(d.id)
        val date = LocalDate.parse(d.date)
        require(d.createdAtMillis >= 0 && d.algorithmVersion == "adaptive-v1")
        require(d.policy.enabled && d.trainingCoverageConfirmed)
        policy(d.policy, d.goal, d.previousAdjustmentKcal)
        require(d.nextAdjustmentKcal.isFinite() && d.nextAdjustmentKcal in d.policy.lowerAdjustmentKcal!!..d.policy.upperAdjustmentKcal!!)
        val delta = abs(d.nextAdjustmentKcal - d.previousAdjustmentKcal)
        val step = d.policy.stepKcal!!
        require(delta > 0 && delta <= step + max(1e-9, abs(step) * 1e-12))
        listOf(d.baselineKcal, d.previousTargetKcal, d.nextTargetKcal).forEach { require(it.isFinite() && it > 0 && it <= 20000) }
        require(d.inputFingerprint.matches(Regex("[a-f0-9]{64}")))
        val e = d.evidence
        val from = LocalDate.parse(e.windowStart); val end = LocalDate.parse(e.windowEnd)
        require(end.toEpochDay() - from.toEpochDay() == 27L && date > end)
        require(e.registeredEnergyDays == 28 && e.completeIntakeDays == 28 && e.estimatedIntakeDays in 0..28)
        require(e.meanIntakeKcal.isFinite() && e.meanIntakeKcal in 0.0..1e10)
        listOf(e.weightStartKg, e.weightEndKg).forEach { require(it.isFinite() && it > 0 && it <= 500) }
        require(e.weightElapsedDays.isFinite() && e.weightElapsedDays > 0 && e.weightElapsedDays <= 28 && e.weightTrendKgPerWeek.isFinite())
        require(e.weightStartDays in 3..7 && e.weightEndDays in 3..7 && e.weightSource.isNotBlank() && e.weightSource.length <= 100)
        require(e.trainingEpisodes in 0..100000 && e.trainingKnownDurationEpisodes == e.trainingEpisodes && e.trainingDays in 0..28)
        listOf(e.trainingSecondsFirstWeek, e.trainingSecondsLastWeek).forEach { require(it.isFinite() && it in 0.0..1e9) }
        require(e.trainingEpisodesFirstWeek in 0..100000 && e.trainingEpisodesLastWeek in 0..100000)
        // Only arithmetic roundoff is tolerated; a synchronized audit cannot claim a different rule.
        fun matches(actual: Double, expected: Double) = expected.isFinite() &&
            abs(actual - expected) <= max(1e-9, abs(expected) * 1e-12)
        val computedPrevious = d.baselineKcal + d.previousAdjustmentKcal
        val computedNext = d.baselineKcal + d.nextAdjustmentKcal
        require(computedPrevious.isFinite() && computedPrevious > 0 && computedPrevious <= 20000)
        require(computedNext.isFinite() && computedNext > 0 && computedNext <= 20000)
        require(matches(d.previousTargetKcal, computedPrevious))
        require(matches(d.nextTargetKcal, computedNext))
        val recomputedRate = (e.weightEndKg - e.weightStartKg) * 7 / e.weightElapsedDays
        require(matches(e.weightTrendKgPerWeek, recomputedRate))
        require(when {
            recomputedRate > d.policy.trendMaxKgPerWeek!! -> d.nextAdjustmentKcal < d.previousAdjustmentKcal
            recomputedRate < d.policy.trendMinKgPerWeek!! -> d.nextAdjustmentKcal > d.previousAdjustmentKcal
            else -> false
        }) { "Шаг не соответствует диапазону тренда сохранённого правила" }
        return d
    }
}

/** A transparent user-controlled step rule. It does not estimate kcal per kg or prescribe a rate. */
object NutritionAdaptive {
    fun evaluate(profile: NutritionProfile, days: List<NutritionDayTotal>, fitness: NutritionAdaptiveFitness,
                 history: List<NutritionTargetDecision>, today: LocalDate, trainingCoverageConfirmed: Boolean = false): NutritionAdaptiveReview {
        val end = today.toEpochDay() - 1
        val from = end - 27
        val energy = fitness.expenditure.filter { it.day in from..end && it.totalKcal.isFinite() && it.totalKcal > 0 }.sortedBy { it.day }
        val weight = fitness.weights.filter { it.day in from..end && it.kilograms.isFinite() && it.kilograms > 0 && it.kilograms <= 500 }.sortedBy { it.day }
        val first = weight.filter { it.day <= from + 6 }
        val last = weight.filter { it.day >= end - 6 }
        val training = fitness.training.filter { it.day in from..end }.sortedBy { it.id }
        val firstTraining = training.filter { it.day <= from + 6 }
        val lastTraining = training.filter { it.day >= end - 6 }
        val intake = days.filter { LocalDate.parse(it.date).toEpochDay() in from..end }.sortedBy { it.date }
        val complete = intake.filter { it.complete && it.meals > 0 && it.nutrient("energy_kcal")?.let { n -> n.complete && n.amount != null && n.amount.isFinite() } == true }
        val elapsed = if (first.isNotEmpty() && last.isNotEmpty()) last.map { it.day.toDouble() }.average() - first.map { it.day.toDouble() }.average() else null
        val rate = elapsed?.takeIf { it > 0 }?.let { (last.map { w -> w.kilograms }.average() - first.map { w -> w.kilograms }.average()) * 7 / it }
        fun knownDuration(t: NutritionTrainingObservation) = t.seconds?.let { it.isFinite() && it > 0 && it <= 1e9 } == true
        fun seconds(t: List<NutritionTrainingObservation>) = t.filter(::knownDuration).sumOf { it.seconds!! }
        val facts = NutritionAdaptiveFacts(LocalDate.ofEpochDay(from).toString(), LocalDate.ofEpochDay(end).toString(),
            energy.size, complete.size, complete.count { it.nutrient("energy_kcal")!!.estimated }, first.size, last.size, rate, elapsed,
            training.size, training.count(::knownDuration), training.map { it.day }.distinct().size, seconds(firstTraining) / 3600,
            seconds(lastTraining) / 3600, firstTraining.size, lastTraining.size, training.count { it.ambiguous })
        val fingerprint = fingerprint(profile, intake, fitness.copy(expenditure = energy, weights = weight, training = training), history, today)
        val reasons = mutableListOf<String>()
        val p = profile.adaptivePolicy
        if (p == null) reasons += "Адаптация не настроена: задайте собственный диапазон тренда, шаг, границы и интервал пересмотра."
        else if (!p.enabled) reasons += "Адаптация выключена."
        else runCatching { NutritionAdaptiveValidation.policy(p, profile.goal, profile.energyAdjustmentKcal) }.exceptionOrNull()?.let { reasons += it.message ?: "Параметры правила неполны." }
        if (profile.localOwnerId == null || profile.localOwnerId != fitness.ownerId) reasons += "Аккаунт входных данных изменился; откройте экран заново."
        if (profile.energyKcal != null) reasons += "Задана ручная цель энергии: она имеет приоритет, адаптивный шаг недоступен."
        if (energy.size != 28 || energy.map { it.day }.distinct().size != 28) reasons += "Общий расход зарегистрирован за ${energy.map { it.day }.distinct().size} из 28 дней; нужны все даты окна."
        if (complete.size != 28 || complete.map { it.date }.distinct().size != 28) reasons += "Полный дневник с известной энергией всех позиций есть за ${complete.map { it.date }.distinct().size} из 28 дней."
        if (first.map { it.day }.distinct().size < 3 || last.map { it.day }.distinct().size < 3 || first.size > 7 || last.size > 7)
            reasons += "Нужны минимум 3 дня измерения массы в каждой крайней неделе: сейчас ${first.size} и ${last.size}."
        if ((first + last).map { it.day }.distinct().size != first.size + last.size) reasons += "За одну дату получено несколько значений массы; сначала выберите одно суточное измерение."
        if ((first + last).map { it.source }.distinct().size != 1 || (first + last).any { it.source.isBlank() || it.source.length > 100 }) reasons += "Измерения массы крайних недель не имеют одного сопоставимого источника."
        if (rate == null || !rate.isFinite()) reasons += "Недостаточно разнесённых по времени измерений массы для скорости в кг/неделю."
        if (!fitness.canonicalReady) reasons += "Данные тренировок ещё загружаются; пока полноту периода проверить нельзя."
        if (training.any { it.ambiguous }) reasons += "Есть неоднозначные эпизоды тренировок; сначала проверьте их объединение."
        if (training.any { !knownDuration(it) }) reasons += "У ${training.count { !knownDuration(it) }} эпизодов неизвестна длительность; часы не считаются полными."
        if (training.size > 100000 || training.map { it.id }.distinct().size != training.size || seconds(firstTraining) > 1e9 || seconds(lastTraining) > 1e9)
            reasons += "Количество или длительности эпизодов требуют проверки перед расчётом."
        if (firstTraining.map { it.sport }.toSet() != lastTraining.map { it.sport }.toSet()) reasons += "Набор видов тренировок крайних недель различается; правило не считает такие нагрузки сопоставимыми."
        if (!trainingCoverageConfirmed) reasons += "Полнота тренировок за показанный период не подтверждена: день без эпизода ещё не означает отдых."
        val latest = history.maxOfOrNull { LocalDate.parse(it.date).toEpochDay() }
        if (latest != null && p?.reviewIntervalDays != null && today.toEpochDay() - latest < p.reviewIntervalDays)
            reasons += "Следующий пересмотр возможен ${LocalDate.ofEpochDay(latest + p.reviewIntervalDays)} по выбранному вами интервалу."
        val baseline = energy.filter { it.day >= end - 13 }.map { it.totalKcal }.takeIf { it.isNotEmpty() }?.average()
        val meanIntake = complete.mapNotNull { it.nutrient("energy_kcal")?.amount }.takeIf { it.isNotEmpty() }?.average()
        if (baseline == null || !baseline.isFinite() || baseline <= 0 || baseline > 20000 || meanIntake == null || !meanIntake.isFinite() || meanIntake !in 0.0..1e10)
            reasons += "Значения расхода или питания требуют проверки перед расчётом."
        if (reasons.isNotEmpty()) return NutritionAdaptiveReview(fingerprint, facts, reasons.distinct(), false, null)
        check(p != null && rate != null && elapsed != null && baseline != null && meanIntake != null)
        if (rate in p.trendMinKgPerWeek!!..p.trendMaxKgPerWeek!!) return NutritionAdaptiveReview(fingerprint, facts, emptyList(), true, null)
        val direction = if (rate > p.trendMaxKgPerWeek!!) -1 else 1
        val change = BigDecimal.valueOf(p.stepKcal!!).multiply(BigDecimal.valueOf(direction.toLong()))
        val next = BigDecimal.valueOf(profile.energyAdjustmentKcal).add(change).toDouble().coerceIn(p.lowerAdjustmentKcal!!, p.upperAdjustmentKcal!!)
        if (next == profile.energyAdjustmentKcal) return NutritionAdaptiveReview(fingerprint, facts, listOf("Достигнута выбранная вами граница поправки; численного шага нет."), false, null)
        val beforeTarget = baseline + profile.energyAdjustmentKcal
        val afterTarget = baseline + next
        if (beforeTarget <= 0 || afterTarget <= 0 || beforeTarget > 20000 || afterTarget > 20000)
            return NutritionAdaptiveReview(fingerprint, facts, listOf("Настроенная поправка выводит цель за поддерживаемый диапазон; проверьте свои границы."), false, null)
        val evidence = NutritionAdaptiveEvidence(facts.windowStart, facts.windowEnd, 28, 28, facts.estimatedDays, meanIntake,
            first.map { it.kilograms }.average(), last.map { it.kilograms }.average(), elapsed, rate, first.size, last.size,
            first.first().source, training.size, training.size, facts.trainingDays, seconds(firstTraining), seconds(lastTraining), firstTraining.size, lastTraining.size)
        val decision = NutritionTargetDecision(UUID.nameUUIDFromBytes(("adaptive-v1:" + fitness.ownerId + ":" + fingerprint).toByteArray()).toString(),
            today.toString(), 0, goal = profile.goal, policy = p, previousAdjustmentKcal = profile.energyAdjustmentKcal, nextAdjustmentKcal = next,
            baselineKcal = baseline, previousTargetKcal = beforeTarget, nextTargetKcal = afterTarget,
            inputFingerprint = fingerprint, trainingCoverageConfirmed = true, evidence = evidence)
        NutritionAdaptiveValidation.decision(decision)
        return NutritionAdaptiveReview(fingerprint, facts, emptyList(), false, NutritionAdaptiveProposal(fitness.ownerId, profile, decision))
    }

    private fun fingerprint(profile: NutritionProfile, days: List<NutritionDayTotal>, f: NutritionAdaptiveFitness,
                            history: List<NutritionTargetDecision>, today: LocalDate): String {
        val j = JSONObject().put("owner", f.ownerId).put("today", today.toString()).put("profile", NutritionJson.profile(profile))
            .put("profileVersion", profile.localVersion).put("canonicalReady", f.canonicalReady)
        j.put("energy", JSONArray().apply { f.expenditure.forEach { put(JSONArray().put(it.day).put(it.totalKcal)) } })
        j.put("weight", JSONArray().apply { f.weights.forEach { put(JSONArray().put(it.day).put(it.kilograms).put(it.source)) } })
        j.put("training", JSONArray().apply { f.training.forEach { put(JSONArray().put(it.id).put(it.day).put(it.sport)
            .put(it.seconds?.let { seconds -> if (seconds.isFinite()) seconds else seconds.toString() } ?: JSONObject.NULL).put(it.ambiguous)) } })
        j.put("diary", JSONArray().apply { days.forEach { d -> val n = d.nutrient("energy_kcal")
            put(JSONArray().put(d.date).put(d.complete).put(d.meals).put(n?.amount ?: JSONObject.NULL).put(n?.complete ?: false).put(n?.estimated ?: false)) } })
        j.put("history", JSONArray().apply { history.sortedBy { it.id }.forEach { put(JSONArray().put(it.id).put(it.date).put(it.nextAdjustmentKcal)) } })
        return MessageDigest.getInstance("SHA-256").digest(j.toString().toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
