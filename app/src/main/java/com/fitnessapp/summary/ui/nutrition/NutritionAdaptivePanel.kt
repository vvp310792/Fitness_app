package com.fitnessapp.summary.ui.nutrition

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.fitnessapp.summary.nutrition.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate
import kotlin.math.abs

@Composable
internal fun NutritionTargetExplanation(profile: NutritionProfile, targets: NutritionTargets) {
    Text(if (profile.energyKcal != null) "Энергия задана вручную; правило её не заменит."
        else "Энергия: средний зарегистрированный общий расход и подтверждённая вами поправка. Это оценочный ориентир.", style = MaterialTheme.typography.bodySmall)
    Text("Белки: ${if (profile.proteinG != null) "вручную" else "стартовые 20% энергии"}; жиры: ${if (profile.fatG != null) "вручную" else "стартовые 30%"}; углеводы: ${if (profile.carbohydrateG != null) "вручную" else "стартовые 50%"}. Доли не являются персональной нормой.", style = MaterialTheme.typography.bodySmall)
    val macros = NutritionAnalytics.macroTargetEnergy(targets)
    val energy = targets.energyKcal
    if (macros != null && energy != null && abs(macros - energy) > 1e-6)
        Text("Сумма целей БЖУ по 4/9/4: ${nf(macros)} ккал; энергетическая цель: ${nf(energy)}. Ручные БЖУ не перераспределяются автоматически.", style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun NutritionAdaptivePanel(repo: NutritionRepository, profile: NutritionProfile, days: List<NutritionDayTotal>,
                                   fitness: NutritionAdaptiveFitness, history: List<NutritionTargetDecision>, today: LocalDate,
                                   blockedReasons: List<String> = emptyList(), onSettings: () -> Unit) {
    val initial = remember(profile, days, fitness, history, today) { NutritionAdaptive.evaluate(profile, days, fitness, history, today) }
    var coverageConfirmed by rememberSaveable(fitness.ownerId, initial.fingerprint) { mutableStateOf(false) }
    var historyLimit by rememberSaveable { mutableIntStateOf(10) }
    var pending by remember { mutableStateOf<NutritionAdaptiveProposal?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val review = remember(profile, days, fitness, history, today, coverageConfirmed) {
        NutritionAdaptive.evaluate(profile, days, fitness, history, today, coverageConfirmed)
    }
    LaunchedEffect(initial.fingerprint, blockedReasons) {
        pending = null; error = null
        if (blockedReasons.isNotEmpty()) coverageConfirmed = false
    }
    NutritionCard(Modifier.testTag("nutrition-adaptive-panel")) {
        Text("Настраиваемая адаптация ориентира", style = MaterialTheme.typography.titleMedium)
        val f = review.facts
        Text("Окно ${f.windowStart} — ${f.windowEnd}. Расход: ${f.energyDays}/28 дат; полное питание с известной энергией: ${f.intakeDays}/28. Оценочные порции/состав: ${f.estimatedDays} дней.", style = MaterialTheme.typography.bodySmall)
        Text("Масса в крайних неделях: ${f.weightDaysFirst} и ${f.weightDaysLast} измеренных дней." +
            (f.rateKgPerWeek?.let { " Наблюдаемый тренд: ${nf(it)} кг/неделю, интервал средних дат ${nf(f.elapsedWeightDays!!)} дней." } ?: " Скорость пока неизвестна."), style = MaterialTheme.typography.bodySmall)
        Text("Учтённые тренировки: ${f.episodeCount} эпизодов в ${f.trainingDays}/28 датах. Длительность известна у ${f.knownDurationCount}/${f.episodeCount}. Неоднозначных эпизодов: ${f.ambiguousEpisodes}.", style = MaterialTheme.typography.bodySmall)
        Text("Крайние недели: ${nf(f.firstWeekHours)} и ${nf(f.lastWeekHours)} известных часов; ${f.firstWeekEpisodes} и ${f.lastWeekEpisodes} эпизодов. Неизвестные длительности не равны нулю. Даты без эпизода не считаются отдыхом до вашей проверки.", style = MaterialTheme.typography.bodySmall)
        Text("Используется общий расход: калории тренировок второй раз не прибавляются. Сходство часов не доказывает одинаковую физиологическую нагрузку.", style = MaterialTheme.typography.bodySmall)
        if (profile.adaptivePolicy?.enabled == true) {
            Row {
                Checkbox(coverageConfirmed, { coverageConfirmed = it }, enabled = !busy && blockedReasons.isEmpty(), modifier = Modifier.testTag("nutrition-training-coverage"))
                Text("Я проверил все тренировки за ${f.windowStart} — ${f.windowEnd}: пропусков учёта нет, дни без занятий действительно без тренировок.", modifier = Modifier.padding(top = 12.dp))
            }
            Text("Подтверждение относится только к этому аккаунту и текущим данным; при изменении входных записей оно сбрасывается.", style = MaterialTheme.typography.bodySmall)
        }
        (blockedReasons + review.reasons).distinct().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (review.withinRange && blockedReasons.isEmpty()) Text("Наблюдаемый тренд входит в ваш диапазон. Изменение поправки не предлагается.")
        if (blockedReasons.isEmpty()) review.proposal?.let { proposal ->
            val d = proposal.decision
            Text("По вашему правилу: расчётный тренд ${inputNumber(d.evidence.weightTrendKgPerWeek)} кг/неделю вне диапазона ${inputNumber(d.policy.trendMinKgPerWeek!!)}…${inputNumber(d.policy.trendMaxKgPerWeek!!)}.")
            Text("Предложение: поправка ${inputNumber(d.previousAdjustmentKcal)} → ${inputNumber(d.nextAdjustmentKcal)} ккал; ориентир ${nf(d.previousTargetKcal)} → ${nf(d.nextTargetKcal)} ккал.")
            Text("Основание: средний общий расход ${nf(d.baselineKcal)} ккал; среднее зарегистрированное питание ${nf(d.evidence.meanIntakeKcal)} ккал. Использован только выбранный вами шаг и границы, без перевода кг в ккал.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { pending = proposal }, enabled = !busy, modifier = Modifier.testTag("nutrition-adaptive-review")) { Text("Проверить и применить шаг") }
        }
        Text("Изменения применяются только после вашего подтверждения. Точность расчёта зависит от записей питания, массы и расхода.", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onSettings, enabled = !busy) { Text("Настроить моё правило") }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        notice?.let { Text(it) }; error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (history.isNotEmpty()) {
            HorizontalDivider()
            Text("Подтверждённые изменения", style = MaterialTheme.typography.titleSmall)
            history.take(historyLimit).forEach { d ->
                var details by rememberSaveable(d.id) { mutableStateOf(false) }
                Text("${d.date}: поправка ${nf(d.previousAdjustmentKcal)} → ${nf(d.nextAdjustmentKcal)} ккал; ориентир на момент решения ${nf(d.nextTargetKcal)} ккал.")
                TextButton(onClick = { details = !details }) { Text(if (details) "Скрыть основание" else "Показать основание") }
                if (details) {
                    val e = d.evidence
                    Text("${e.windowStart} — ${e.windowEnd}; расход/полный дневник ${e.registeredEnergyDays}/${e.completeIntakeDays} дней; оценочных дней ${e.estimatedIntakeDays}. Масса ${nf(e.weightStartKg)} → ${nf(e.weightEndKg)} кг за ${nf(e.weightElapsedDays)} дней между средними датами; тренд ${nf(e.weightTrendKgPerWeek)} кг/неделю (${e.weightSource}).", style = MaterialTheme.typography.bodySmall)
                    Text("Нагрузка: ${e.trainingEpisodes} эпизодов; крайние недели ${nf(e.trainingSecondsFirstWeek / 3600)} / ${nf(e.trainingSecondsLastWeek / 3600)} ч. Полнота подтверждена при принятии. Выбранный диапазон тренда ${inputNumber(d.policy.trendMinKgPerWeek!!)}…${inputNumber(d.policy.trendMaxKgPerWeek!!)} кг/неделю; шаг ${inputNumber(d.policy.stepKcal!!)}, границы ${inputNumber(d.policy.lowerAdjustmentKcal!!)}…${inputNumber(d.policy.upperAdjustmentKcal!!)} ккал; интервал ${d.policy.reviewIntervalDays} дней.", style = MaterialTheme.typography.bodySmall)
                    Text("Изменение настроек не переписывает сохранённое основание.", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (history.size > historyLimit) TextButton(onClick = { historyLimit += 10 }) { Text("Показать более ранние решения") }
        }
    }
    pending?.let { proposal ->
        AlertDialog(onDismissRequest = { if (!busy) pending = null }, title = { Text("Применить выбранный шаг?") },
            text = { Text("Поправка изменится с ${inputNumber(proposal.decision.previousAdjustmentKcal)} на ${inputNumber(proposal.decision.nextAdjustmentKcal)} ккал. Ручные БЖУ сохранятся. Основание решения будет записано в историю; при изменении данных действие остановится.") },
            confirmButton = { TextButton(enabled = !busy, onClick = { scope.launch {
                busy = true; error = null
                try {
                    repo.applyAdaptiveProposal(proposal, proposal.decision.inputFingerprint)
                    pending = null; coverageConfirmed = false; notice = "Поправка применена; основание сохранено в истории."
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { pending = null; error = e.message ?: "Предложение не применено." }
                finally { busy = false }
            } }) { Text("Подтверждаю применение") } },
            dismissButton = { TextButton(onClick = { pending = null }, enabled = !busy) { Text("Отмена") } })
    }
}
