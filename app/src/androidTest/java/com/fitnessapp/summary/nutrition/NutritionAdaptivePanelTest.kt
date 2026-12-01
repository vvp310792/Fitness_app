package com.fitnessapp.summary.nutrition

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.fitnessapp.summary.ui.nutrition.NutritionAdaptivePanel
import com.fitnessapp.summary.ui.theme.FitnessSummaryTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class NutritionAdaptivePanelTest {
    @get:Rule val compose = createComposeRule()

    @Test fun changedInputClearsConsentAndOnlyExplicitConfirmationPersistsStep() {
        AdaptiveTestStore().use { store ->
            val initial = runBlocking { store.seed() }
            val days = runBlocking { store.days() }
            val fitness = mutableStateOf(store.fitness)
            val visible = mutableStateOf(true)
            val writes = AtomicInteger(0)
            store.repository.onChange = { writes.incrementAndGet() }
            compose.setContent {
                val profile by remember { store.repository.observeProfile() }.collectAsState(initial)
                val history by remember { store.repository.observeTargetDecisions() }.collectAsState(emptyList())
                FitnessSummaryTheme {
                    if (visible.value) Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        NutritionAdaptivePanel(store.repository, profile, days, fitness.value, history, store.today, onSettings = {})
                    }
                }
            }
            try {
                compose.onNodeWithTag("nutrition-adaptive-review").assertDoesNotExist()
                compose.onNodeWithTag("nutrition-training-coverage").performScrollTo().performClick()
                compose.onNodeWithTag("nutrition-adaptive-review").performScrollTo()
                screenshot()
                compose.onNodeWithTag("nutrition-adaptive-review").performClick()
                compose.onNodeWithText("Применить выбранный шаг?").assertIsDisplayed()
                assertEquals(0.0, runBlocking { store.repository.getProfile() }.energyAdjustmentKcal, 0.0)
                compose.runOnIdle {
                    store.fitness = store.fitness.copy(training = store.fitness.training.mapIndexed { i, t ->
                        if (i == 0) t.copy(seconds = 3700.0) else t
                    })
                    fitness.value = store.fitness
                }
                compose.waitForIdle()
                compose.onNodeWithText("Применить выбранный шаг?").assertDoesNotExist()
                compose.onNodeWithTag("nutrition-training-coverage").assertIsOff()
                compose.onNodeWithTag("nutrition-adaptive-review").assertDoesNotExist()
                assertTrue(runBlocking { store.repository.observeTargetDecisions().first() }.isEmpty())

                compose.onNodeWithTag("nutrition-training-coverage").performScrollTo().performClick()
                compose.onNodeWithTag("nutrition-adaptive-review").performScrollTo().performClick()
                compose.onNodeWithText("Отмена").performClick()
                assertEquals(0, writes.get())
                compose.onNodeWithTag("nutrition-adaptive-review").performScrollTo().performClick()
                compose.onNodeWithText("Подтверждаю применение").performClick()
                compose.waitUntil(15000) { writes.get() == 1 }
                val saved = runBlocking { store.repository.getProfile() }
                assertEquals(-100.0, saved.energyAdjustmentKcal, 0.0)
                assertEquals(initial.proteinG, saved.proteinG)
                val audit = runBlocking { store.repository.observeTargetDecisions().first() }.single()
                assertEquals(3700.0, audit.evidence.trainingSecondsFirstWeek, 0.0)
                assertTrue(audit.trainingCoverageConfirmed)
                compose.onNodeWithText("Подтверждённые изменения").performScrollTo().assertIsDisplayed()
            } finally { compose.runOnIdle { visible.value = false } }
        }
    }

    private fun screenshot() {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "nutrition-flow").apply { mkdirs() }
        File(directory, "adaptive_proposal.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
