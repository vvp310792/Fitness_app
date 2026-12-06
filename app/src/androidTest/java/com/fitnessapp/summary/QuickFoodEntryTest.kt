package com.fitnessapp.summary

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fitnessapp.summary.nutrition.NutritionRepository
import com.fitnessapp.summary.ui.nutrition.QuickNutritionEntry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/** Local-only fixture: the camera contract is intercepted, not a real photo or model benchmark. */
@RunWith(AndroidJUnit4::class)
class QuickFoodEntryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun cancelCameraCreatesNoMealAndSuccessCreatesOneQueuedDraft() {
        val app = ApplicationProvider.getApplicationContext<FitnessSummaryApp>()
        val repo = app.nutritionRepository
        check(repo.owner.value == NutritionRepository.LOCAL_OWNER)
        runBlocking { repo.setServerUrl("") }
        val before = runBlocking { repo.observeMeals().first().map { it.id }.toSet() }
        var launches = 0
        var success = false
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                check(contract is ActivityResultContracts.TakePicture)
                launches++
                if (success) {
                    val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                    try {
                        requireNotNull(app.contentResolver.openOutputStream(input as Uri)).use {
                            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it))
                        }
                    } finally { bitmap.recycle() }
                }
                dispatchResult(requestCode, success)
            }
        }
        val registryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        try {
            compose.setContent {
                MaterialTheme {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                        QuickNutritionEntry(app)
                    }
                }
            }
            compose.onNodeWithTag("quick-food-camera").assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertEquals(1, launches)
            assertEquals(before, runBlocking { repo.observeMeals().first().map { it.id }.toSet() })
            compose.runOnIdle { success = true }
            compose.onNodeWithTag("quick-food-camera").performClick()
            compose.waitUntil(15000) {
                runBlocking { repo.observeMeals().first().any { it.id !in before && it.recognitionState == "queued" } }
            }
            val row = runBlocking { repo.observeMeals().first().single { it.id !in before } }
            assertEquals(2, launches)
            assertEquals("draft", row.status)
            assertEquals(LocalDate.now().toString(), row.date)
            assertEquals(1, row.photos.size)
            assertTrue(row.photos.single().sha256.isNotBlank())
            assertTrue(repo.photos.exists(repo.owner.value, row.photos.single()))
            compose.waitUntil(15000) { compose.onAllNodesWithTag("quick-food-open").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("quick-food-open").performClick()
            compose.onNodeWithTag("nutrition-meal-editor").assertIsDisplayed()
        } finally {
            runBlocking { repo.observeMeals().first().filter { it.id !in before }.forEach { repo.deleteMeal(it.id) } }
        }
    }
}
