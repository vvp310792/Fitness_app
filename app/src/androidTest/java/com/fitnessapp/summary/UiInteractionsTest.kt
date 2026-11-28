package com.fitnessapp.summary

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.test.platform.app.InstrumentationRegistry
import com.fitnessapp.summary.analytics.TrendPoint
import java.io.File
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fitnessapp.summary.ui.components.*
import com.fitnessapp.summary.ui.theme.FitnessSummaryTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class UiInteractionsTest {
    @get:Rule val compose=createComposeRule()

    @Test fun denseTrendMedianAndMeanStayAvailable() {
        val points=(0L..4380L).filter{it%4L!=0L && it !in 1000L..1450L}
            .map{TrendPoint(16000L+it,5f+(it%20L).toFloat()+(if(it%137L==0L)75f else 0f))}
        var mode by mutableStateOf(TrendSmoothing.MEDIAN)
        compose.setContent {
            FitnessSummaryTheme(darkTheme=true) {
                androidx.compose.material3.Surface(color=MaterialTheme.colorScheme.surface) {
                    CompositionLocalProvider(LocalTrendSmoothing provides mode) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            TextButton(onClick={mode=TrendSmoothing.MEAN}){Text("Среднее")}
                            TrendChart(points,16000L,20380L,Color(0xFF2DD4BF),{v->v.toInt().toString()},
                                smoothWindowDays=180,floorAtZero=true)
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("скользящая медиана",substring=true).assertIsDisplayed()
        // Use a distinct directory, so the existing smoke test cannot erase it.
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(context.getExternalFilesDir(null),"trend-regression").apply{mkdirs()}
        fun shot(name:String) {
            val bitmap=compose.onRoot().captureToImage().asAndroidBitmap()
            File(dir,name).outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
        }
        shot("median_12y_dark.png")
        compose.onNodeWithText("Среднее",substring=false).performClick()
        compose.onNodeWithText("скользящее среднее",substring=true).assertIsDisplayed()
        shot("mean_12y_dark.png")
    }

    @Test fun weeklyCyclingVolumeShowsMeanEvenInMedianMode() {
        val weeks=(0 until 599).map { i ->
            TrendPoint(16000L+7L*i,if(i%4==0 || i in 200..203) 50f+(i%7)*10f else 0f)
        }
        compose.setContent {
            FitnessSummaryTheme(darkTheme=true) {
                androidx.compose.material3.Surface(color=MaterialTheme.colorScheme.surface) {
                    CompositionLocalProvider(LocalTrendSmoothing provides TrendSmoothing.MEDIAN) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text("Велосипед")
                            TrendChart(weeks,16000L,20186L,Color(0xFF34D399),{v->v.toInt().toString()+" км"},
                                smoothWindowDays=180,floorAtZero=true,maxGapDays=7,weeklyVolume=true)
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("Столбцы — километры за неделю.",substring=true).assertIsDisplayed()
        compose.onNodeWithText("скользящее среднее",substring=true).assertIsDisplayed()
        compose.onNodeWithText("скользящая медиана",substring=true).assertDoesNotExist()
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dir=File(context.getExternalFilesDir(null),"trend-regression").apply{mkdirs()}
        val bitmap=compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir,"weekly_cycling_12y_dark.png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
    }

    @Test fun destructiveActionNeedsExplicitConfirmation() {
        val actions=AtomicInteger()
        compose.setContent {
            FitnessSummaryTheme {
                ConfirmAction("Удалить импорт","Удалить историю?","Проверка подтверждения") { actions.incrementAndGet() }
            }
        }
        compose.onNodeWithText("Удалить импорт").performClick()
        compose.onNodeWithText("Удалить историю?").assertIsDisplayed()
        compose.onNodeWithText("Отмена").performClick()
        compose.runOnIdle { assertEquals(0,actions.get()) }
        compose.onNodeWithText("Удалить импорт").performClick()
        compose.onNodeWithText("Удалить",substring=false).performClick()
        compose.runOnIdle { assertEquals(1,actions.get()) }
    }

    @Test fun settingsDisclosureKeepsDetailsReachable() {
        compose.setContent {
            FitnessSummaryTheme {
                ExpandableSection("Импорт истории","Источники") { Text("Импорт Strava") }
            }
        }
        compose.onNodeWithText("Импорт Strava").assertDoesNotExist()
        compose.onNodeWithText("Импорт истории").performClick()
        compose.onNodeWithText("Импорт Strava").assertIsDisplayed()
        compose.onNodeWithText("Импорт истории").performClick()
        compose.onNodeWithText("Импорт Strava").assertDoesNotExist()
    }

    @Test fun emptyListIsOnlyReportedAfterFirstEmission() {
        val gate=CompletableDeferred<Unit>()
        val source=flow { gate.await();emit(emptyList<String>()) }
        compose.setContent {
            FitnessSummaryTheme {
                val data=readScreen(source)
                Column {
                    ReadStatus(listOf(data),{})
                    if(data.loaded && data.value.orEmpty().isEmpty())Text("Нет измерений")
                }
            }
        }
        compose.onNodeWithText("Нет измерений").assertDoesNotExist()
        compose.onNodeWithText("Загружаем измерения…",substring=true).assertIsDisplayed()
        gate.complete(Unit)
        compose.waitUntil(5000) { compose.onAllNodesWithText("Нет измерений").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Нет измерений").assertIsDisplayed()
    }

    @Test fun secondaryOnlyChartAndAccessiblePointNavigation() {
        compose.setContent {
            FitnessSummaryTheme {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    TrendChart(emptyList(),16000L,16020L,Color(0xFF0E7490),{it.toInt().toString()},
                        secondary=listOf(TrendPoint(16001L,7f),TrendPoint(16009L,9f)),
                        secondaryLabel="Оценка")
                }
            }
        }
        compose.onNodeWithText("Нет данных за этот период.").assertDoesNotExist()
        compose.onNodeWithText("Оценка: 9",substring=true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Предыдущее измерение").performScrollTo().performClick()
        compose.onNodeWithText("Оценка: 7",substring=true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Следующее измерение").performClick()
        compose.onNodeWithText("Оценка: 9",substring=true).assertIsDisplayed()
    }

    @Test fun largeFontMetricsAndDetailsRemainReadable() {
        compose.setContent {
            val density=LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,1.5f)) {
                FitnessSummaryTheme(darkTheme=true) {
                    androidx.compose.material3.Surface {
                        Column(Modifier.fillMaxWidth().padding(12.dp).verticalScroll(rememberScrollState())) {
                            Row(Modifier.fillMaxWidth()) {
                                MetricCard("🔥","Расход энергии","12 345",Color.Red,Modifier.weight(1f),unit="ккал")
                                MetricCard("👟","Шаги","12 345",Color.Green,Modifier.weight(1f))
                            }
                            StatRow("Последняя проверенная копия","28 ноября 2026, 23:00")
                            ExpandableSection("Источники данных","История и обновления") { Text("Проверяемая история") }
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("ккал").assertIsDisplayed()
        compose.onNodeWithText("Источники данных").performScrollTo().performClick()
        compose.onNodeWithText("Проверяемая история").performScrollTo().assertIsDisplayed()
        val dir=File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),"trend-regression").apply{mkdirs()}
        val bitmap=compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir,"large_font_150_dark.png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
    }
}
