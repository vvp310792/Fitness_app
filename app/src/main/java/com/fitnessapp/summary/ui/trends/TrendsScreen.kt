package com.fitnessapp.summary.ui.trends

import androidx.compose.runtime.CompositionLocalProvider
import com.fitnessapp.summary.ui.components.TrendSmoothing
import com.fitnessapp.summary.ui.components.LocalTrendSmoothing
import com.fitnessapp.summary.ui.components.readScreen
import com.fitnessapp.summary.ui.components.ReadStatus
import com.fitnessapp.summary.ui.components.rememberCurrentDate
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.mutableStateOf
import com.fitnessapp.summary.analytics.ArchiveResult
import com.fitnessapp.summary.analytics.WorkoutPeriod
import com.fitnessapp.summary.data.DayView
import com.fitnessapp.summary.sync.BodyProjection
import com.fitnessapp.summary.ui.workouts.WorkoutTotals

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import com.fitnessapp.summary.ui.components.presentationIcon
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.fitnessapp.summary.FitnessSummaryApp
import com.fitnessapp.summary.analytics.Insight
import com.fitnessapp.summary.analytics.InsightTone
import com.fitnessapp.summary.analytics.LifestyleAnalytics
import com.fitnessapp.summary.analytics.LifestyleInputs
import com.fitnessapp.summary.analytics.DistanceSport
import com.fitnessapp.summary.analytics.IntensityAnalytics
import com.fitnessapp.summary.analytics.IntensityBreakdown
import com.fitnessapp.summary.analytics.ZoneLadders
import com.fitnessapp.summary.analytics.ZoneSource
import com.fitnessapp.summary.analytics.LiftSession
import com.fitnessapp.summary.analytics.StrengthAnalytics
import com.fitnessapp.summary.analytics.SportDistanceAnalytics
import com.fitnessapp.summary.analytics.SportWeek
import com.fitnessapp.summary.analytics.StrengthLift
import com.fitnessapp.summary.analytics.TrendPoint
import com.fitnessapp.summary.ui.components.EmptyState
import com.fitnessapp.summary.ui.components.InfoCard
import com.fitnessapp.summary.ui.components.SectionHeader
import com.fitnessapp.summary.ui.components.StatRow
import com.fitnessapp.summary.ui.components.TrendChart
import com.fitnessapp.summary.analytics.ZoneShare
import com.fitnessapp.summary.ui.theme.MetricPalette
import com.fitnessapp.summary.ui.theme.metricPalette
import com.fitnessapp.summary.util.formatCount
import com.fitnessapp.summary.util.formatDayMonth
import com.fitnessapp.summary.util.formatDays
import com.fitnessapp.summary.util.formatDecimal
import com.fitnessapp.summary.util.formatDuration
import com.fitnessapp.summary.util.formatDistance
import com.fitnessapp.summary.util.formatSleepDuration
import com.fitnessapp.summary.util.garminSportName
import java.time.LocalDate

// Now that the history walk pulls everything Garmin has rather than a fixed 90 days,
// the windows go past a quarter and then past a year: weight, VO2max or resting heart
// rate across three years show a shape - a slow drift, last winter against this one -
// that no twelve-week view contains. Depth costs nothing here: the rows are already in
// Room, and a window with no data behind it just draws "нет данных за этот период".
private val WINDOWS = listOf(
    28 to "4 недели",
    84 to "12 недель",
    182 to "полгода",
    365 to "год",
    730 to "2 года",
    1095 to "3 года",
    // Five years reaches past the start of this account's Garmin history (Dec 2021), so it
    // is the window that shows all of it - and the one where a year-on-year shape, rather
    // than a season, is what the chart is for.
    1825 to "5 лет",
    // Twelve reaches the start of the imported Strava history (2015). Added with that
    // import and not before: a window that cannot contain a single session is not an
    // empty chart, it is a chart that looks broken - and until the import there was
    // nothing older than 2021 to put in it.
    4380 to "12 лет"
)

/**
 * Trends longer than a week, plus the plain-language reading of them (analytics/).
 *
 * The insights come first because they're the answer; the charts under them are the
 * evidence, in the same order, so every verdict can be checked against the line it was
 * drawn from. Everything here is Garmin-derived and therefore gated on the Garmin login -
 * an install without it gets a pointer to the Я tab, not an empty grid of charts.
 */
// FlowRow is still marked experimental in Compose Foundation 1.7 (BOM 2024.12.01), but
// it is the layout for the window chips: they must wrap, not scroll off the edge.
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun TrendsScreen(app:FitnessSummaryApp,onSettings:()->Unit={}) {
    val today=rememberCurrentDate()
    var windowIndex by rememberSaveable{mutableIntStateOf(0)}
    var category by rememberSaveable{mutableStateOf("all")}
    var smoothingName by rememberSaveable{mutableStateOf(TrendSmoothing.MEDIAN.name)}
    val smoothing=TrendSmoothing.entries.firstOrNull{it.name==smoothingName} ?: TrendSmoothing.MEDIAN
    var periodMenu by remember{mutableStateOf(false)}
    var categoryMenu by remember{mutableStateOf(false)}
    val categories=listOf("all" to "Обзор","activity" to "Активность","recovery" to "Восстановление","body" to "Тело",
        "strength" to "Силовые","endurance" to "Выносливость")
    val listState=rememberLazyListState()
    val scope=rememberCoroutineScope()
    var retry by remember{mutableIntStateOf(0)}
    fun show(name:String)=category=="all" || category==name
    val windowDays = WINDOWS[windowIndex].first
    val from = today.minusDays((windowDays - 1).toLong())
    val fromEpoch = from.toEpochDay()
    val toEpoch = today.toEpochDay()

    val smoothWindow = LifestyleAnalytics.smoothWindowDaysFor(windowDays)

    val summariesRead=readScreen(remember(windowDays,fromEpoch,toEpoch) { app.unifiedRead.observeGarminDays(fromEpoch, toEpoch) },retry)
    val summaries=summariesRead.value.orEmpty()
    val sleepsRead=readScreen(remember(windowDays,fromEpoch,toEpoch) { app.unifiedRead.observeGarminSleeps(fromEpoch, toEpoch) },retry)
    val sleeps=sleepsRead.value.orEmpty()
    val hrvsRead=readScreen(remember(windowDays,fromEpoch,toEpoch) { app.database.garminHrvDao().observeRange(fromEpoch, toEpoch) },retry)
    val hrvs=hrvsRead.value.orEmpty()
    val readinessRead=readScreen(remember(windowDays,fromEpoch,toEpoch) { app.database.garminReadinessDao().observeRange(fromEpoch, toEpoch) },retry)
    val readiness=readinessRead.value.orEmpty()
    val trainingRead=readScreen(remember(windowDays,fromEpoch,toEpoch) { app.database.garminTrainingDao().observeRange(fromEpoch, toEpoch) },retry)
    val training=trainingRead.value.orEmpty()
    val bodyDaysRead=readScreen(remember(windowDays,fromEpoch,toEpoch) { app.unifiedRead.observeBodyDays(fromEpoch,toEpoch) },retry)
    val bodyDays=bodyDaysRead.value.orEmpty()
    val weights=remember(bodyDays) { bodyDays.mapNotNull { it.garmin } }
    val scaleWeights=remember(bodyDays) { bodyDays.mapNotNull { it.scale } }
    val archiveRead=readScreen(remember(app) { app.unifiedRead.observeArchive() },retry)
    val archive=archiveRead.value
    val period=remember(archive,fromEpoch,toEpoch) { WorkoutPeriod.between(archive,fromEpoch,toEpoch) }
    val activities=period.garminActivities
    val healthRowsRead=readScreen(remember(windowDays,fromEpoch,toEpoch) { app.unifiedRead.observeHealthDays(fromEpoch,toEpoch) },retry)
    val healthRows=healthRowsRead.value.orEmpty()
    val healthDays=remember(healthRows) { healthRows.map { it.summary } }
    val strengthSetsRead=readScreen(remember(windowDays,fromEpoch,toEpoch) { app.unifiedRead.observeStrengthSets(fromEpoch, toEpoch) },retry)
    val strengthSets=strengthSetsRead.value.orEmpty()
    val fitDaysRead=readScreen(remember(windowDays,fromEpoch,toEpoch) { app.database.fitDayDao().observeRange(fromEpoch, toEpoch) },retry)
    val fitDays=fitDaysRead.value.orEmpty()

    // Google Fit sits beneath Health Connect, which sits beneath Garmin - see
    // LifestyleAnalytics.withFitFallback. Only the charts get it: the insight rules are
    // about metrics only the watch produces, and a phone pedometer from 2016 has no
    // business inside a verdict about recovery.
    val daysWithFit = remember(healthDays, fitDays) { DayView.mergeRange(healthDays,emptyList(),emptyList(),fitDays) }
    val mergedDays=remember(healthDays,summaries,sleeps,fitDays) { DayView.mergeRange(healthDays,summaries,sleeps,fitDays) }

    // Two facts about the ACCOUNT, not about the chosen period: when the watch started
    // counting, and how far the phone's count sits below it. Computed over everything and
    // deliberately not keyed to the chips - an estimate that moves when the axis moves is not
    // an estimate, which is the same reason HRmax is sampled over a fixed year.
    val allGarminDays by remember(toEpoch) { app.unifiedRead.observeGarminDays(0, toEpoch) }.collectAsState(initial = emptyList())
    val allFitDays by remember(toEpoch) { app.database.fitDayDao().observeRange(0, toEpoch) }.collectAsState(initial = emptyList())
    val stepGap = remember(allFitDays, allGarminDays) {
        LifestyleAnalytics.phoneStepGap(allFitDays, allGarminDays)
    }
    val watchFrom = remember(allGarminDays) { LifestyleAnalytics.firstWatchDay(allGarminDays) }

    // Weekly kilometres per sport, from both sources with the duplicates dropped. Computed
    // once for all three sports: the de-duplication has to see every session, not one
    // sport's worth, or a ride would be matched against a run.
    val sportWeeks = remember(period, windowDays) {
        val merged = period.sportSessions()
        DistanceSport.entries
            .map { it to SportDistanceAnalytics.weeks(it, merged, from, today) }
            .filter { (_, weeks) -> weeks.any { it.meters > 0 } }
    }
    // Sports with real distance that matched no bucket. Named on screen rather than
    // silently dropped: an unrecognised Garmin sport key looks exactly like a sport that
    // was never synced, and that ambiguity is what cost months of missing rides once.
    val unclassifiedSports = remember(activities) { SportDistanceAnalytics.unclassified(activities) }

    // Every recorded session of the window, from both sources, de-duplicated once - the
    // same merge the distance charts do, but keeping all sports rather than three.
    val intensitySessions = remember(period) { period.intensitySessions() }

    // The zones the user actually has configured in Garmin - the authoritative ladder,
    // read rather than modelled (see analytics/ZoneBoundaries).
    val garminZones by remember { app.database.garminHeartRateZoneDao().observeAll() }
        .collectAsState(initial = emptyList())
    val hrMaxOverride by app.heartRateZones.hrMax.collectAsState()

    // The fallback estimate is computed over a FIXED year, not over the selected period.
    // Reading it off the chip window made every boundary move when the period changed, and
    // made this screen and the Я tab disagree about the same number.
    val sampleFrom = remember(today) { today.minusDays((IntensityAnalytics.HR_MAX_SAMPLE_DAYS - 1).toLong()) }
    val samplePeriod=remember(archive,sampleFrom,toEpoch) { WorkoutPeriod.between(archive,sampleFrom.toEpochDay(),toEpoch) }
    val suggestedHrMax=remember(samplePeriod) { IntensityAnalytics.suggestHrMax(samplePeriod.intensitySessions()) }

    // Every ladder Garmin has configured, not just DEFAULT: it counts a run on the running
    // profile and the gym on the default one, and the card must not contradict that.
    val ladders = remember(garminZones, hrMaxOverride, suggestedHrMax) {
        ZoneLadders.of(garminZones, hrMaxOverride, suggestedHrMax)
    }
    val intensity = remember(intensitySessions, ladders) {
        ladders?.let { IntensityAnalytics.breakdown(intensitySessions, it) }
    }

    // Sessions per lift, recomputed only when the imported sets or the window change.
    val liftSessions = remember(strengthSets) {
        StrengthLift.entries
            .map { it to StrengthAnalytics.sessionsOf(strengthSets, it) }
            .filter { (_, sessions) -> sessions.isNotEmpty() }
    }

    val inputs = remember(summaries, sleeps, hrvs, readiness, training, weights, activities, healthDays, scaleWeights) {
        LifestyleInputs(today, summaries, sleeps, hrvs, readiness, training, weights, activities, healthDays, scaleWeights)
    }
    val insights = remember(inputs) { LifestyleAnalytics.insights(inputs) }
    val palette = metricPalette()

    val nothingFromGarmin=mergedDays.isEmpty() && readiness.isEmpty() && hrvs.isEmpty() && bodyDays.isEmpty() && healthRows.isEmpty() && training.isEmpty()
    val reads=listOf(summariesRead,sleepsRead,hrvsRead,readinessRead,trainingRead,bodyDaysRead,archiveRead,healthRowsRead,strengthSetsRead,fitDaysRead)

    CompositionLocalProvider(LocalTrendSmoothing provides smoothing) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Text("Тренды",style=MaterialTheme.typography.headlineMedium) }
        stickyHeader {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(vertical=4.dp),
                verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) {
                        OutlinedButton(onClick={periodMenu=true},modifier=Modifier.fillMaxWidth()){
                            Text("Период: "+WINDOWS[windowIndex].second+" ▾")
                        }
                        DropdownMenu(expanded=periodMenu,onDismissRequest={periodMenu=false}) {
                            WINDOWS.forEachIndexed { i,(_,label)->DropdownMenuItem(text={Text(label)},onClick={
                                windowIndex=i;periodMenu=false;scope.launch{listState.scrollToItem(0)}
                            }) }
                        }
                    }
                    Box(Modifier.weight(1f)) {
                        OutlinedButton(onClick={categoryMenu=true},modifier=Modifier.fillMaxWidth()){
                            Text((categories.firstOrNull{it.first==category}?.second ?: "Обзор")+" ▾")
                        }
                        DropdownMenu(expanded=categoryMenu,onDismissRequest={categoryMenu=false}) {
                            categories.forEach { (key,label)->DropdownMenuItem(text={Text(label)},onClick={
                                category=key;categoryMenu=false;scope.launch{listState.scrollToItem(0)}
                            }) }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    TrendSmoothing.entries.forEach{mode->
                        FilterChip(selected=smoothing==mode,onClick={smoothingName=mode.name},
                            label={Text(mode.label)},modifier=Modifier.weight(1f).heightIn(min=48.dp))
                    }
                }
            }
        }
        if(reads.any{!it.loaded || it.failed})item { ReadStatus(reads,{retry++},onSettings) }
        if(reads.all{it.loaded && !it.failed}) {
            val absent=when(category) {
                "body"->bodyDays.isEmpty()
                "strength"->liftSessions.isEmpty()
                "endurance"->sportWeeks.isEmpty() && intensitySessions.isEmpty() && training.isEmpty()
                else->false
            }
            if(absent)item { InfoCard("Нет измерений в этой категории") {
                Text("Выберите другой период или проверьте подключённые источники.")
                TextButton(onClick=onSettings){Text("Источники данных")}
            } }
        }

        if(archive!=null && show("activity")) item { InfoCard("Тренировки за период") { WorkoutTotals(period,detailed=false) } }
        if (nothingFromGarmin) {
            if(reads.all{it.loaded && !it.failed})item {
                EmptyState(
                    emoji = "📈",
                    // With an imported gym log on screen above, "нет трендов" would be a lie -
                    // it is the Garmin half specifically that is missing.
                    title = if (liftSessions.isEmpty() && period.episodes.isEmpty()) "Нет измерений за период" else "Нет дневных измерений за период",
                    message = if (app.garminAuth.isLoggedIn) {
                        "Данные Garmin ещё не загружены. Нажмите «Вся история» во вкладке «Я» — для трендов нужно хотя бы две недели."
                    } else {
                        "Аналитика строится на данных Garmin напрямую: Sleep Score, ВСР, готовность, стресс. Войдите в Garmin во вкладке «Я»."
                    }
                )
            }
            // All three of these have their own sources - Health Connect workouts and an
            // imported gym log - so no Garmin data is no reason to hide any of them.
            if(show("endurance")) {
                intensitySection(intensity,suggestedHrMax,intensitySessions.size,palette)
                sportDistanceSection(sportWeeks,unclassifiedSports,fromEpoch,toEpoch,smoothWindow,palette.distance,period.distanceReviewGroupCount)
            }
            if(show("strength"))strengthSection(liftSessions,fromEpoch,toEpoch,smoothWindow,palette.workout)
            return@LazyColumn
        }

        if (category=="all" && insights.isNotEmpty()) {
            item { SectionHeader("Что видно за последнюю неделю") }
            insights.forEach { insight ->
                item(key = insight.title) { InsightCard(insight, palette.readiness, palette.distance, palette.calories) }
            }
        }

        item { SectionHeader("Тренды за ${WINDOWS[windowIndex].second}") }
        item {
            Text(
                text = "Точки — измерения. Яркая линия — "+smoothing.description+" за "+formatDays(smoothWindow)+". Для недельного километража всегда используется среднее, включая нулевые недели. Графики без измерений за период скрыты.",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if(show("recovery")) {
        trendCard("Готовность к тренировке", LifestyleAnalytics.readinessTrend(readiness), fromEpoch, toEpoch, palette.readiness, smoothWindow, floorAtZero = true, sourceLabel="Garmin") { it.toInt().toString() }
        trendCard("Оценка сна", LifestyleAnalytics.sleepScoreTrend(sleeps), fromEpoch, toEpoch, palette.sleep, smoothWindow, floorAtZero = true, sourceLabel="Garmin") { it.toInt().toString() }
        trendCard("Длительность сна", mergedDays.filter { it.sleepTotalMinutes>0 }.map { TrendPoint(it.dateEpochDay,it.sleepTotalMinutes.toFloat()) }, fromEpoch, toEpoch, palette.sleep, smoothWindow, goal = 480f, sourceLabel="Garmin, Health Connect / Google Health, архив Google Fit") { formatSleepDuration(it.toInt()) }

        val latestHrv = hrvs.lastOrNull { it.hasBaseline }
        trendCard(
            "ВСР за ночь, мс",
            LifestyleAnalytics.hrvTrend(hrvs), fromEpoch, toEpoch, palette.hrv, smoothWindow,
            sourceLabel = "Garmin",
            band = latestHrv?.let { it.baselineBalancedLow.toFloat()..it.baselineBalancedUpper.toFloat() },
            footnote = latestHrv?.let { "Закрашено: ваша базовая линия ${it.baselineBalancedLow}–${it.baselineBalancedUpper} мс" }
        ) { it.toInt().toString() }

        // Resting heart rate, split by whether the watch actually recorded that night.
        //
        // Garmin publishes a resting rate every day, but on a day the watch spent off the
        // wrist overnight it is derived from the quietest waking hour instead, and runs
        // several beats high. Mixing the two produced a confident upward trend that was
        // mostly a change in wearing habits. Solid line: nights the watch measured. Dashed:
        // the rest - same metric, same unit, same colour, so it stays inside the one-series
        // rule while making the artefact visible instead of hiding it.
        val nights = LifestyleAnalytics.nightDays(sleeps, daysWithFit)
        val rhrNights = LifestyleAnalytics.restingHeartRateTrend(summaries, daysWithFit, nights)
        val rhrNoNight = LifestyleAnalytics.restingHeartRateNoNightTrend(summaries, daysWithFit, nights)
        val rhrGap = LifestyleAnalytics.restingHeartRateNightGap(summaries, daysWithFit, nights)
        if (rhrNights.isNotEmpty() || rhrNoNight.isNotEmpty()) {
            // No night at all in this window: draw what there is rather than an empty chart
            // that reads as a broken screen, and say plainly that none of it is verified.
            val nothingVerified = rhrNights.isEmpty()
            trendCard(
                "Пульс покоя",
                if (nothingVerified) rhrNoNight else rhrNights,
                fromEpoch, toEpoch, palette.heart, smoothWindow,
                secondary = if (nothingVerified) emptyList() else rhrNoNight,
                secondaryLabel="Без ночной записи",
                sourceLabel="Garmin; резерв — Health Connect / Google Health и архив Google Fit",
                footnote = when {
                    nothingVerified ->
                        "За этот период часы не измерили ни одной ночи, поэтому весь график — " +
                            "дни без ночной записи. В такие дни Garmin считает пульс покоя по самому " +
                            "тихому часу бодрствования, и он систематически выше настоящего."
                    rhrNoNight.isEmpty() ->
                        "Все точки — дни, когда часы измерили ночь."
                    else ->
                        "Сплошная линия — ${rhrNights.size} дней, когда часы измерили ночь: только это " +
                            "настоящий пульс покоя. Пунктир — ${rhrNoNight.size} дней без ночной записи, " +
                            "там Garmin считает его по самому тихому часу бодрствования" +
                            (if (rhrGap != null) ", и по вашим данным он выше на $rhrGap уд/мин" else "") +
                            ". В средние и в выводы выше идут только дни с ночью."
                }
            ) { it.toInt().toString() }
        }
        trendCard("Стресс, средний за день", LifestyleAnalytics.stressTrend(summaries), fromEpoch, toEpoch, palette.stress, smoothWindow, floorAtZero = true, goal = 50f, footnote = "Пунктир: 50 — граница зоны низкого стресса по Garmin", sourceLabel="Garmin") { it.toInt().toString() }
        trendCard("Энергия при пробуждении", LifestyleAnalytics.bodyBatteryWakeTrend(summaries), fromEpoch, toEpoch, palette.bodyBattery, smoothWindow, floorAtZero = true, goal = 50f, sourceLabel="Garmin") { it.toInt().toString() }
        // The step chart is the one place where the imported years and the watch years sit on
        // the same axis, and the instrument changed between them. The size of that change is
        // measured on this person's own overlapping days, never assumed.
        }
        if(show("activity")) {
        val stepsNote = if (stepGap != null && watchFrom != null && fromEpoch < watchFrom) {
            "До ${formatDayMonth(java.time.LocalDate.ofEpochDay(watchFrom))} " +
                "${java.time.LocalDate.ofEpochDay(watchFrom).year} шаги считал телефон из Google Fit — " +
                "он занижает на ${stepGap.percentLower}% (измерено по ${stepGap.days} дням, где есть оба источника). " +
                "Ступенька на графике в этом месте — смена прибора, а не привычек."
        } else {
            null
        }
        trendCard("Шаги", LifestyleAnalytics.stepsTrend(summaries, daysWithFit), fromEpoch, toEpoch, palette.steps, smoothWindow, floorAtZero = true, goal = 10000f, footnote = stepsNote, sourceLabel="Garmin; резерв — Health Connect / Google Health и архив Google Fit") { formatCount(it.toLong()) }

        // Total and active on one chart: same unit, same metric seen two ways, and the
        // gap between the lines is the resting burn. Solid is the total because that is
        // what "калории за день" means; dashed is the part training moved.
        val totalCalories = LifestyleAnalytics.caloriesTrend(summaries, daysWithFit, active = false)
        val activeCalories = LifestyleAnalytics.caloriesTrend(summaries, daysWithFit, active = true)
        if (totalCalories.isNotEmpty() || activeCalories.isNotEmpty()) {
            trendCard(
                "Калории за день",
                totalCalories.ifEmpty { activeCalories },
                fromEpoch, toEpoch, palette.calories, smoothWindow,
                floorAtZero = true,
                secondary = if (totalCalories.isEmpty()) emptyList() else activeCalories,
                secondaryLabel="Активные калории",
                sourceLabel="Garmin; резерв — Health Connect / Google Health и архив Google Fit",
                footnote = if (totalCalories.isNotEmpty() && activeCalories.isNotEmpty()) {
                    "Сплошная линия — всего за день, пунктир — активные. Расстояние между ними — расход в покое."
                } else null
            ) { formatCount(it.toLong()) }
        }
        trendCard("Интенсивные минуты за день", LifestyleAnalytics.intensityMinutesTrend(summaries), fromEpoch, toEpoch, palette.workout, smoothWindow, floorAtZero = true, footnote = "Интенсивные минуты считаются вдвое, как в Garmin. Недельная цель — на вкладке «Неделя».", sourceLabel="Garmin") { it.toInt().toString() }

        }
        if(show("endurance")) {
        val vo2 = LifestyleAnalytics.vo2MaxTrend(training)
        if (vo2.isNotEmpty()) trendCard("VO2max", vo2, fromEpoch, toEpoch, palette.training, smoothWindow, sourceLabel="Garmin") { formatDecimal(it) }

        val acute = LifestyleAnalytics.acuteLoadTrend(training)
        if (acute.isNotEmpty()) {
            val latest = training.lastOrNull { it.hasLoad }
            trendCard(
                "Острая нагрузка (7 дней)", acute, fromEpoch, toEpoch, palette.training, smoothWindow, floorAtZero = true,
                sourceLabel = "Garmin",
                goal = latest?.dailyTrainingLoadChronic?.takeIf { it > 0 }?.toFloat(),
                footnote = latest?.let { "Пунктир: хроническая нагрузка ${it.dailyTrainingLoadChronic}. Оптимум по Garmin — острая в пределах 0,8–1,3 от хронической." }
            ) { it.toInt().toString() }
        }

        }
        if(show("activity")) {
        val floorsByDay=summaries.filter { it.floorsAscended>0 }.associate { it.dateEpochDay to it.floorsAscended.toFloat() }.toMutableMap()
        healthRows.forEach { r -> r.floors?.let { v -> floorsByDay.putIfAbsent(r.summary.dateEpochDay,v.toFloat()) } }
        trendCard("Этажи",floorsByDay.entries.sortedBy { it.key }.map { TrendPoint(it.key,it.value) },fromEpoch,toEpoch,palette.steps,smoothWindow,floorAtZero=true, sourceLabel="Garmin, дополнительно Google Health") { formatDecimal(it) }
        trendCard("Средний пульс за день",mergedDays.filter { it.avgHeartRate>0 }.map { TrendPoint(it.dateEpochDay,it.avgHeartRate.toFloat()) },fromEpoch,toEpoch,palette.heart,smoothWindow, sourceLabel="Health Connect / Google Health, архив Google Fit") { formatDecimal(it) }
        trendCard("Дневная дистанция",mergedDays.filter { it.distanceMeters>0 }.map { TrendPoint(it.dateEpochDay,it.distanceMeters/1000f) },fromEpoch,toEpoch,palette.distance,smoothWindow,floorAtZero=true, sourceLabel="Garmin; резерв — Health Connect / Google Health и архив Google Fit") { "${formatDecimal(it)} км" }
        }
        if(show("body")) {
        val weightPoints = bodyDays.map { TrendPoint(it.day,it.weightGrams/1000f) }
        for(source in listOf(BodyProjection.Z,BodyProjection.G,BodyProjection.H,BodyProjection.GH)) {
            val values=bodyDays.filter { it.source==source }
            trendCard("Жир, % · $source",values.filter { it.fatPercent>0 }.map { TrendPoint(it.day,it.fatPercent) },fromEpoch,toEpoch,palette.weight,smoothWindow,maxGapDays=30,sourceLabel=source) { formatDecimal(it) }
            trendCard("Вода, % · $source",values.filter { it.waterPercent>0 }.map { TrendPoint(it.day,it.waterPercent) },fromEpoch,toEpoch,palette.weight,smoothWindow,maxGapDays=30,sourceLabel=source) { formatDecimal(it) }
            val muscleTitle=if(source==BodyProjection.G) "Скелетная мышечная масса Garmin, кг" else "Мышечная масса, кг · $source"
            trendCard(muscleTitle,values.filter { it.muscleGrams>0 }.map { TrendPoint(it.day,it.muscleGrams/1000f) },fromEpoch,toEpoch,palette.weight,smoothWindow,maxGapDays=30,sourceLabel=source) { formatDecimal(it) }
        }
        if (weightPoints.isNotEmpty()) trendCard("Вес, кг", weightPoints, fromEpoch, toEpoch, palette.weight, smoothWindow,maxGapDays=30,
            sourceLabel=bodyDays.map{it.source}.distinct().joinToString(" / "),
            footnote=bodyDays.flatMap{it.matchingWeightSources}.distinct().takeIf{it.isNotEmpty()}?.let{
                "Такие же значения за отдельные дни есть также в: "+it.joinToString(" / ")+". Совпадение не доказывает первоисточник."
            }) { formatDecimal(it) }

        }
        if(show("endurance")) {
            intensitySection(intensity,suggestedHrMax,intensitySessions.size,palette)
            sportDistanceSection(sportWeeks,unclassifiedSports,fromEpoch,toEpoch,smoothWindow,palette.distance,period.distanceReviewGroupCount)
        }
        if(show("strength"))strengthSection(liftSessions,fromEpoch,toEpoch,smoothWindow,palette.workout)

        item {
            Text(
                text = "Все выводы — простые правила поверх метрик Garmin, без модели: порог и число дней, на которых он построен, всегда названы в самом выводе.",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
    }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.trendCard(
    title: String,
    points: List<TrendPoint>,
    fromEpoch: Long,
    toEpoch: Long,
    accent: Color,
    smoothWindowDays: Int,
    floorAtZero: Boolean = false,
    goal: Float? = null,
    band: ClosedFloatingPointRange<Float>? = null,
    secondary: List<TrendPoint> = emptyList(),
    footnote: String? = null,
    maxGapDays:Long=1L,
    secondaryLabel:String="Вторая серия",
    sourceLabel:String,
    formatValue: (Float) -> String
) {
    if(points.none{it.epochDay in fromEpoch..toEpoch} && secondary.none{it.epochDay in fromEpoch..toEpoch})return
    item(key = title) {
        InfoCard(title = title) {
            Text("Источник показателя: $sourceLabel",style=MaterialTheme.typography.labelMedium,
                color=MaterialTheme.colorScheme.onSurfaceVariant)
            TrendChart(
                points = points,
                fromEpochDay = fromEpoch,
                toEpochDay = toEpoch,
                accent = accent,
                formatValue = formatValue,
                floorAtZero = floorAtZero,
                smoothWindowDays = smoothWindowDays,
                goal = goal,
                band = band,
                secondary = secondary,
                maxGapDays=maxGapDays,
                secondaryLabel=secondaryLabel,
                modifier = Modifier.padding(top = 4.dp)
            )
            if (footnote != null) {
                Text(
                    text = footnote,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            val measuredDays=(points.asSequence()+secondary.asSequence()).map{it.epochDay}
                .filter{it in fromEpoch..toEpoch}.distinct().count()
            StatRow("Дней с измерениями", "$measuredDays из ${toEpoch-fromEpoch+1}")
        }
    }
}

/**
 * Where the training time of the period actually sat, by heart-rate zone.
 *
 * The one question the rest of this screen could not answer. Volume is visible on every
 * chart above; intensity was visible nowhere, so a period whose hours were cut on purpose
 * and whose intensity was cut by accident looked exactly like a well-managed one.
 *
 * Three things the card has to say out loud, because each of them would otherwise be read
 * as more than it is:
 *
 * 1. **Which HRmax the bands came from** - the user's own number, or a floor estimated
 *    from what the watch happened to record. Every boundary moves with it.
 * 2. **That a session is charged whole to the zone of its average.** The app has no
 *    per-minute heart rate (see [IntensityAnalytics]), so this narrows the distribution
 *    towards the middle. Printing percentages without that is printing a measurement.
 * 3. **What carried no heart rate at all.** Swimming usually does not, and a swim block
 *    quietly missing from "where my training time went" is the same failure mode as an
 *    unrecognised sport key - which cost this project months of missing rides once.
 *
 * Independent of the Garmin login, like the two sections below it: Health Connect
 * workouts carry an average heart rate too.
 */
private fun androidx.compose.foundation.lazy.LazyListScope.intensitySection(
    breakdown: IntensityBreakdown?,
    suggestedHrMax: Int?,
    sessionCount: Int,
    palette: MetricPalette
) {
    if (sessionCount == 0) return

    item { SectionHeader("Пульсовые зоны") }

    // Nothing knows the boundaries: no zones configured in Garmin, no manual maximum, and
    // too few sessions carry a usable maximum to estimate one. Guessing from age isn't
    // possible - the app never asks for a birth year. Say what is missing, don't invent it.
    if (breakdown == null) {
        item(key = "intensity-no-hrmax") {
            InfoCard(title = "Зоны пока не из чего построить") {
                Text(
                    text = "Обычно они читаются прямо из Garmin — там они уже настроены. " +
                        "Если вы вошли в Garmin, нажмите «Синхронизировать» во вкладке «Я»: " +
                        "зоны подтягиваются одним запросом. Если входа нет, задайте " +
                        "максимальный пульс вручную там же, в «Пульсовые зоны» — от него " +
                        "посчитаются границы по формуле Garmin.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    val bounds = breakdown.boundaries
    item {
        Text(
            text = buildString {
                when (bounds.source) {
                    ZoneSource.GARMIN -> {
                        append("Границы взяты из ваших настроек Garmin")
                        if (bounds.sport.isNotBlank() && !bounds.sport.equals("DEFAULT", true)) {
                            append(" (профиль ${bounds.sport})")
                        }
                        append(".")
                        if (bounds.maxHeartRate > 0) append(" Максимальный пульс ${bounds.maxHeartRate} уд/мин.")
                    }
                    ZoneSource.MANUAL ->
                        append("Границы посчитаны от максимального пульса ${bounds.maxHeartRate} уд/мин, " +
                            "который вы задали вручную.")
                    ZoneSource.ESTIMATED ->
                        append("Garmin не отдал ваши зоны, поэтому границы посчитаны от оценки " +
                            "максимального пульса ${bounds.maxHeartRate} уд/мин — см. ниже.")
                }
                val real = breakdown.sessionsWithRealZones
                val avg = breakdown.sessionsFromAverage
                when {
                    avg == 0 ->
                        append(" Минуты посчитал сам Garmin по посекундному пульсу каждой тренировки — " +
                            "это настоящее время в зонах, а не оценка.")
                    real == 0 ->
                        append(" Garmin пока не отдал поминутную раскладку ни по одной тренировке периода, " +
                            "поэтому зона определяется по СРЕДНЕМУ пульсу сессии и вся её длительность идёт " +
                            "в одну зону. Так распределение уже реального: края занижены, середина завышена. " +
                            "Нажмите «Синхронизировать» во вкладке «Я» — раскладка подтягивается по одной " +
                            "тренировке за раз.")
                    else ->
                        append(" По $real ${declineWorkouts(real)} минуты посчитал сам Garmin по посекундному " +
                            "пульсу; ещё $avg ${declineWorkouts(avg)} раскладки нет, они отнесены целиком к зоне " +
                            "своего среднего пульса — у них края занижены.")
                }
            },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    item(key = "intensity-zones") {
        InfoCard(title = "Распределение времени") {
            breakdown.zones.forEach { share ->
                ZoneRow(
                    share = share,
                    percent = breakdown.sharePercent(share),
                    accent = palette.zoneColor(share.zone.number),
                    // One ladder - print its bounds. Several - printing any one pair would
                    // be wrong for the other sports, so the zone stands on its name.
                    showRange = breakdown.laddersInPlay.size <= 1
                )
            }
            StatRow(
                "Всего с пульсом",
                "${formatDuration(breakdown.totalMinutes)} · ${breakdown.totalSessions} трен."
            )

            // The sessions that could not be placed, named rather than dropped: a wrist
            // that reads nothing underwater would otherwise silently shrink the swimming
            // half of the training week and leave the percentages looking complete.
            if (breakdown.sessionsWithoutHeartRate > 0) {
                Text(
                    text = "Без пульса: ${breakdown.sessionsWithoutHeartRate} трен., " +
                        "${formatDuration(breakdown.minutesWithoutHeartRate)} — в распределение " +
                        "не вошли (" +
                        breakdown.sportsWithoutHeartRate.entries.take(5)
                            .joinToString(", ") { "${garminSportName(it.key)} — ${it.value}" } +
                        ").",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }

            if (breakdown.laddersInPlay.size > 1) {
                Text(
                    text = "Границы в уд/мин у зон разные по видам спорта — Garmin считает " +
                        breakdown.laddersInPlay.joinToString(", ") { garminSportName(it.sport) } +
                        " по своим профилям, и минуты выше посчитаны именно так. " +
                        "Сами границы — во вкладке «Я» → «Пульсовые зоны».",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }

            if (bounds.source == ZoneSource.ESTIMATED && suggestedHrMax != null) {
                Text(
                    text = "Оценка — 95-й процентиль ваших собственных максимумов за " +
                        "${formatDays(IntensityAnalytics.HR_MAX_SAMPLE_DAYS)}: $suggestedHrMax уд/мин. " +
                        "Это нижняя граница, а не оценка максимума: видно только те усилия, которые " +
                        "действительно были, и после лёгкого сезона число выходит заниженным, а все " +
                        "зоны вместе с ним — сдвинутыми вниз. Надёжнее взять зоны из Garmin " +
                        "(«Я» → «Синхронизировать») или задать свой максимум вручную.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}

/**
 * One zone as a labelled row: name, its own bpm band, how long and what share of the
 * period sat there, and a bar whose LENGTH carries the value.
 *
 * Deliberately not a stacked bar. Five colours cannot hold both contrast against the
 * surface and separation from each other (see MetricPalette) - the same wall the sleep
 * stages hit - so the colour only reinforces an ordering the text already states.
 */
@Composable
private fun ZoneRow(share: ZoneShare, percent: Int, accent: Color, showRange: Boolean = true) {
    val range = share.upperBpmExclusive
        ?.let { "${share.lowerBpm}\u2013${it - 1}" }
        ?: "${share.lowerBpm} и выше"
    Column(modifier = Modifier.padding(vertical = 5.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Z${share.zone.number} · ${share.zone.title}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = if (share.minutes > 0) "${formatDuration(share.minutes)} · $percent%" else "-",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (showRange) "$range уд/мин" else "",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (share.sessions > 0) {
                Text(
                    text = "${share.sessions} трен.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .height(6.dp)
                .background(
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    RoundedCornerShape(3.dp)
                )
        ) {
            // A zone nothing landed in keeps its empty track: the missing bar IS the
            // finding on a period with nothing above the aerobic band.
            if (percent > 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(percent / 100f)
                        .fillMaxHeight()
                        .background(accent, RoundedCornerShape(3.dp))
                )
            }
        }
    }
}

/** "3 тренировки" / "5 тренировок" - Russian agreement, for the sentence above. */
private fun declineWorkouts(count: Int): String =
    com.fitnessapp.summary.util.pluralRu(count, "тренировке", "тренировкам", "тренировкам")

/** The five zone colours by number, so the ramp is indexed in one place only. */
private fun MetricPalette.zoneColor(number: Int): Color = when (number) {
    1 -> zone1
    2 -> zone2
    3 -> zone3
    4 -> zone4
    else -> zone5
}

/**
 * Weekly kilometres for running, cycling and swimming - the volume question the daily
 * charts above cannot answer.
 *
 * Weekly rather than daily on purpose: someone who runs three times a week has a daily
 * distance line that is mostly gaps, and "am I riding more than I was in spring" is not
 * readable from it. One point per week, anchored on its Monday - the same week the
 * "Неделя" tab uses.
 *
 * **A week with no session shows as 0, not as a break in the line** - the only chart here
 * where that is right. Elsewhere a missing day means the watch wasn't measuring; here the
 * absence is the measurement, and a gap would let a line sail through a month off the
 * bike as though nothing had changed. Zeros are only drawn across the stretch that
 * actually holds sessions, so history that was never synced doesn't masquerade as weeks
 * of nothing (see [SportDistanceAnalytics.weeks]).
 *
 * Independent of the Garmin login: Health Connect workouts carry distance too, and a
 * session known to both sources is counted once.
 */
private fun androidx.compose.foundation.lazy.LazyListScope.sportDistanceSection(
    sportWeeks: List<Pair<DistanceSport, List<SportWeek>>>,
    unclassified: Map<String, Int>,
    fromEpoch: Long,
    toEpoch: Long,
    smoothWindowDays: Int,
    accent: Color,
    reviewCount: Int
) {
    if (sportWeeks.isEmpty()) return

    if(reviewCount>0) {
        item(key="sport-distance-review") {
            Text(
                text="В группах возможных дублей (" + reviewCount + ") дистанция учитывается один раз по приоритетному источнику; часть истории ещё требует проверки.",
                style=MaterialTheme.typography.labelMedium,
                color=MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    item { SectionHeader("Объём по неделям") }
    item {
        Text(
            text = "Сумма расстояния за календарную неделю (пн–вс), точка — на понедельник этой недели. " +
                "Бассейн и открытая вода — одно плавание; дорожка, трейл и улица — один бег. " +
                "Неделя без тренировки — это ноль, а не пропуск: именно так видно, когда вид спорта " +
                "выпадал. Последняя неделя ещё идёт, поэтому она обычно ниже остальных.",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    // Everything with distance that isn't one of the three, named outright. Without this a
    // sport key the matcher doesn't know is indistinguishable from a sport that never synced.
    if (unclassified.isNotEmpty()) {
        item(key = "sport-unclassified") {
            Text(
                text = "Не вошли в эти три вида (есть расстояние, но другой спорт): " +
                    unclassified.entries.joinToString(", ") { "${garminSportName(it.key)} — ${it.value}" },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    sportWeeks.forEach { (sport, weeks) ->
        item(key = "sport-${sport.key}") {
            InfoCard(title = sport.title) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    Icon(presentationIcon(sport.emoji),contentDescription=null,tint=MaterialTheme.colorScheme.primary)
                    Text("Единый архив тренировок",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val active = weeks.filter { it.meters > 0 }
                StatRow("Всего за период", formatDistance(weeks.sumOf { it.meters }))
                StatRow("В среднем за неделю", formatDistance((SportDistanceAnalytics.averageKmPerWeek(weeks) * 1000).toInt()))
                weeks.maxByOrNull { it.meters }?.takeIf { it.meters > 0 }?.let {
                    StatRow("Лучшая неделя", "${formatDistance(it.meters)} · ${formatDayMonth(LocalDate.ofEpochDay(it.weekStartEpochDay))}")
                }
                StatRow("Тренировок", weeks.sumOf { it.sessions }.toString())
                // Weeks that held a session against weeks in the window: "8 из 12" says
                // more about consistency than any average over the same period does.
                StatRow("Недель с тренировкой", "${active.size} из ${weeks.size}")
                TrendChart(
                    points = SportDistanceAnalytics.trend(weeks),
                    weeklyVolume=true,
                    maxGapDays=7,
                    fromEpochDay = fromEpoch,
                    toEpochDay = toEpoch,
                    accent = accent,
                    formatValue = { "${formatDecimal(it)} км" },
                    floorAtZero = true,
                    smoothWindowDays = smoothWindowDays,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

/**
 * The base lifts the user actually tracks: what could be lifted once (estimated) against
 * what the work is being done at, per lift, over the same window as everything else.
 *
 * One card per lift and one chart in it: the solid line is the estimated 1RM, the dashed
 * one the working weight. Both in kilograms, both the same colour - it is one measure of
 * one lift seen two ways, and the distance between them is the story (a 1RM that climbs
 * while the working weight sits still is a rep PR, not a load PR).
 *
 * Shown only for lifts that actually have sessions in the window, and independent of the
 * Garmin login: this data comes from an imported gym log, not from a watch.
 */
private fun androidx.compose.foundation.lazy.LazyListScope.strengthSection(
    liftSessions: List<Pair<StrengthLift, List<LiftSession>>>,
    fromEpoch: Long,
    toEpoch: Long,
    smoothWindowDays: Int,
    accent: Color
) {
    if (liftSessions.isEmpty()) return

    item { SectionHeader("Силовые показатели") }
    item {
        Text(
            text = "1ПМ — расчётный разовый максимум по формуле Эпли (вес × (1 + повторы/30)) " +
                "по лучшему подходу тренировки; подходы длиннее ${StrengthAnalytics.MAX_REPS_FOR_ONE_RM} повторов " +
                "в расчёт не идут. Рабочий вес — самый тяжёлый вес, сделанный минимум в двух подходах. " +
                "Сплошная линия на графике — 1ПМ, пунктир — рабочий вес.",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    liftSessions.forEach { (lift, sessions) ->
        item(key = "lift-${lift.key}") {
            val inWindow = sessions.filter { it.dateEpochDay in fromEpoch..toEpoch }
            InfoCard(title = lift.title) {
                Text("Источник: сохранённые силовые подходы",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                if (inWindow.isEmpty()) {
                    Text(
                        text = "Нет тренировок за этот период.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    return@InfoCard
                }
                val last = inWindow.last()
                StatRow("1ПМ (оценка)", "${formatDecimal(last.oneRmKg)} кг")
                StatRow("Рабочий вес", "${formatDecimal(last.workingWeightKg)} кг × ${last.workingReps}")
                StatRow("Лучший подход", "${formatDecimal(last.topWeightKg)} кг × ${last.topReps}")
                StrengthAnalytics.changeKg(inWindow)?.let { change ->
                    val sign = if (change > 0) "+" else ""
                    StatRow("Изменение 1ПМ за период", "$sign${formatDecimal(change)} кг")
                }
                StatRow("Тренировок за период", inWindow.size.toString())
                // A programme can swap the variant (сумо вместо классики) without it being a
                // different lift - name it rather than let the numbers jump unexplained.
                val variants = inWindow.map { it.exerciseName }.distinct()
                if (variants.size > 1) {
                    Text(
                        text = "В этот период: ${variants.joinToString(", ")}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                TrendChart(
                        maxGapDays=21,
                        secondaryLabel="Рабочий вес",
                    points = StrengthAnalytics.oneRmTrend(inWindow),
                    fromEpochDay = fromEpoch,
                    toEpochDay = toEpoch,
                    accent = accent,
                    formatValue = { "${formatDecimal(it)} кг" },
                    smoothWindowDays = smoothWindowDays,
                    secondary = StrengthAnalytics.workingWeightTrend(inWindow),
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun InsightCard(insight: Insight, neutral: Color, good: Color, attention: Color) {
    val accent = when (insight.tone) {
        InsightTone.GOOD -> good
        InsightTone.ATTENTION -> attention
        InsightTone.NEUTRAL -> neutral
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
            // A thin tone stripe rather than a coloured card: the words carry the verdict,
            // the colour only says whether it's a nudge or a pat on the back.
            Column(
                modifier = Modifier
                    .width(4.dp)
                    .padding(vertical = 2.dp)
                    .background(accent, RoundedCornerShape(2.dp))
            ) { Text(" ", style = MaterialTheme.typography.titleMedium) }
            Column(modifier = Modifier.padding(start = 12.dp)) {
                Text(
                    text = "${insight.emoji} ${insight.title}",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = insight.detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    }
}
