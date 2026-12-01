package com.fitnessapp.summary.nutrition

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Recipe/CAS checks use disposable databases and no HTTP, original photos or production diary. */
@RunWith(AndroidJUnit4::class)
class NutritionRecipeRepositoryTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun manualRecipeReturnsOwnerTokensAndRefusesAStaleEditor() = runBlocking {
        withRepository { repository, _ ->
            val first = repository.saveRecipe(NutritionRecipe(name = "CAS template fixture",
                items = listOf(NutritionItem(name = "Ingredient fixture")), localOwnerId = repository.owner.value))
            assertTrue(first.isTemplate)
            assertEquals(repository.owner.value, first.localOwnerId)
            assertEquals(1L, first.localVersion)
            val changed = repository.saveRecipe(first.copy(notes = "new revision"))
            assertEquals(first.localVersion + 1, changed.localVersion)
            try {
                repository.saveRecipe(first.copy(notes = "stale revision"))
                fail("Stale recipe edit must fail")
            } catch (error: NutritionFailure) { assertEquals("local_changed", error.code) }
            try {
                repository.saveRecipe(changed.copy(localOwnerId = "firebase:another-owner-fixture"))
                fail("Recipe from another owner must fail")
            } catch (error: NutritionFailure) { assertEquals("owner_changed", error.code) }
            assertEquals(changed, repository.getRecipe(first.id))
            assertEquals(changed, repository.observeRecipes().first().single())
        }
    }

    @Test fun confirmingAPortionDoesNotDuplicateOrOverwriteARandomIdManualTemplate() = runBlocking {
        withRepository { repository, _ ->
            val ingredient = NutritionItem(name = "Arithmetic fixture", quantity = 1000.0,
                nutrients = listOf(NutrientValue("energy_kcal", "Energy fixture", "kcal", 100.0, "fixture", "version-1")))
            val template = repository.saveRecipe(NutritionRecipe(name = "Measured recipe fixture", items = listOf(ingredient),
                yieldGrams = 400.0, edibleFractions = mapOf(ingredient.id to 0.8),
                retentionFactors = listOf(NutritionRetention(ingredient.id, "energy_kcal", 0.5, "Explicit arithmetic fixture")),
                notes = "Recipe method fixture", localOwnerId = repository.owner.value))
            val autoId = UUID.nameUUIDFromBytes(("confirmed:" + template.name.lowercase()).toByteArray()).toString()
            assertNotEquals(autoId, template.id)
            try {
                repository.mealFromRecipe(template)
                fail("Measured recipe needs an explicit portion")
            } catch (_: IllegalArgumentException) { }
            val portion = repository.mealFromRecipe(template, cookedGrams = 200.0)
            assertEquals("draft", portion.status)
            assertNotEquals(template.id, portion.id)
            assertNotEquals(ingredient.id, portion.items.single().id)
            assertEquals(400.0, portion.items.single().quantity, 0.0)
            assertEquals(200.0, NutritionAnalytics.totals(portion.items).first { it.id == "energy_kcal" }.amount!!, 0.0)
            assertTrue(portion.text.contains("Съедено готового блюда: 200 г"))
            assertTrue(portion.text.contains("выход всего рецепта: 400 г"))
            assertTrue(portion.text.contains("Recipe method fixture"))
            val recorded = repository.saveMeal(portion.copy(status = "confirmed"))
            assertEquals(listOf(template), repository.observeRecipes().first())
            assertNull(repository.getRecipe(autoId))
            val revised = repository.saveRecipe(template.copy(yieldGrams = 500.0))
            assertEquals(500.0, revised.yieldGrams!!, 0.0)
            assertEquals(recorded, repository.getMeal(recorded.id))
        }
    }

    @Test fun recipeWithoutMeasuredYieldRepeatsItsSnapshotWithoutAConversion() = runBlocking {
        withRepository { repository, _ ->
            val item = NutritionItem(name = "Unit fixture", quantity = 2.0, basisQuantity = 1.0, basisUnit = "unit")
            val recipe = repository.saveRecipe(NutritionRecipe(name = "Repeat fixture", items = listOf(item), localOwnerId = repository.owner.value))
            val meal = repository.mealFromRecipe(recipe)
            assertEquals(2.0, meal.items.single().quantity, 0.0)
            assertEquals("unit", meal.items.single().basisUnit)
            assertNotEquals(item.id, meal.items.single().id)
            try {
                repository.mealFromRecipe(recipe, cookedGrams = 100.0)
                fail("Unknown cooked yield must not silently ignore a gram portion")
            } catch (_: IllegalArgumentException) { }
            val longName = repository.saveRecipe(recipe.copy(name = "x".repeat(301)))
            try {
                repository.mealFromRecipe(longName)
                fail("A recipe title must not be silently truncated to the meal title limit")
            } catch (error: IllegalArgumentException) { assertTrue(error.message.orEmpty().contains("300")) }
            assertEquals(longName.name, repository.getRecipe(recipe.id)?.name)
        }
    }

    @Test fun displayedPortionSnapshotIsRejectedWhenAConcurrentTransactionChangesTheRecipe() = runBlocking {
        withRepository { repository, database ->
            val displayed = repository.saveRecipe(NutritionRecipe(name = "Concurrent portion fixture", yieldGrams = 400.0,
                items = listOf(NutritionItem(name = "Ingredient fixture", quantity = 1000.0)), localOwnerId = repository.owner.value))
            val dao = database.dao()
            val original = requireNotNull(dao.record(repository.owner.value, "recipe", displayed.id))
            val changed = displayed.copy(items = displayed.items.map { it.copy(quantity = 2000.0) })
            val writerHoldingTransaction = CompletableDeferred<Unit>()
            val releaseWriter = CompletableDeferred<Unit>()
            val repeatStarted = CompletableDeferred<Unit>()
            withTimeout(15000) {
                coroutineScope {
                    val writer = async(Dispatchers.IO) {
                        database.withTransaction {
                            dao.putRecord(original.copy(payloadJson = NutritionJson.recipe(changed).toString(),
                                localGeneration = original.localGeneration + 1, editGeneration = original.editGeneration + 1))
                            writerHoldingTransaction.complete(Unit)
                            releaseWriter.await()
                        }
                    }
                    try {
                        writerHoldingTransaction.await()
                        val repeat = async(Dispatchers.IO) {
                            repeatStarted.complete(Unit)
                            runCatching { repository.mealFromRecipe(displayed, cookedGrams = 200.0) }
                        }
                        repeatStarted.await()
                        releaseWriter.complete(Unit)
                        writer.await()
                        val failure = repeat.await().exceptionOrNull()
                        assertTrue("An older displayed recipe must not silently use new composition", failure is NutritionFailure)
                        assertEquals("local_changed", (failure as NutritionFailure).code)
                    } finally { releaseWriter.complete(Unit) }
                }
            }
            val current = requireNotNull(repository.getRecipe(displayed.id))
            assertEquals(2000.0, current.items.single().quantity, 0.0)
            assertTrue(repository.observeMeals().first().isEmpty())
            assertEquals(1000.0, repository.mealFromRecipe(current, cookedGrams = 200.0).items.single().quantity, 0.0)
            try {
                repository.mealFromRecipe(current.copy(items = displayed.items), cookedGrams = 200.0)
                fail("Unsaved content cannot borrow the persisted recipe token")
            } catch (error: NutritionFailure) { assertEquals("local_changed", error.code) }
            repository.deleteRecipe(current.id)
            try {
                repository.mealFromRecipe(current, cookedGrams = 200.0)
                fail("A deleted recipe cannot be repeated from an old callback")
            } catch (error: NutritionFailure) { assertEquals("local_changed", error.code) }
        }
    }

    @Test fun aPreviousOwnerCallbackCannotUseTheCurrentOwnersSameIdRecipe() = runBlocking {
        withRepository { repository, database ->
            val currentOwner = repository.owner.value
            val previousOwner = "firebase:previous-owner-fixture"
            val current = repository.saveRecipe(NutritionRecipe(name = "Current account fixture",
                items = listOf(NutritionItem(name = "Current ingredient", quantity = 100.0)), localOwnerId = currentOwner))
            val previous = current.copy(name = "Previous account fixture", localOwnerId = previousOwner,
                items = current.items.map { it.copy(name = "Previous ingredient", quantity = 900.0) })
            val dao = database.dao()
            dao.putRecord(NutritionRecord(previousOwner, "recipe", previous.id,
                payloadJson = NutritionJson.recipe(previous).toString(), editGeneration = previous.localVersion))
            val currentRows = dao.records(currentOwner)
            val previousRows = dao.records(previousOwner)
            try {
                repository.mealFromRecipe(previous)
                fail("A stale account callback must not allocate the current owner's same-ID recipe")
            } catch (error: NutritionFailure) { assertEquals("owner_changed", error.code) }
            try {
                repository.mealFromRecipe(current.copy(localOwnerId = null))
                fail("An unbound recipe must not fall back to the current account")
            } catch (error: NutritionFailure) { assertEquals("owner_changed", error.code) }
            assertEquals(currentRows, dao.records(currentOwner))
            assertEquals(previousRows, dao.records(previousOwner))
            val portion = repository.mealFromRecipe(current)
            assertEquals(currentOwner, portion.localOwnerId)
            assertEquals(100.0, portion.items.single().quantity, 0.0)
        }
    }

    private suspend fun withRepository(block: suspend (NutritionRepository, NutritionDatabase) -> Unit) {
        val name = "nutrition-recipes-${UUID.randomUUID()}.db"
        val database = Room.databaseBuilder(context, NutritionDatabase::class.java, name)
            .addMigrations(NutritionDatabase.MIGRATION_1_2).build()
        try { block(NutritionRepository(context, database), database) } finally { database.close(); context.deleteDatabase(name) }
    }
}
