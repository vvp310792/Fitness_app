package com.fitnessapp.summary.nutrition

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Isolated on-device database tests; never open the application's production nutrition.db. */
@RunWith(AndroidJUnit4::class)
class NutritionMigrationTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun versionOneMigrationPreservesOwnerDataOutboxAndPendingRecognition() = runBlocking {
        val name = "nutrition-migration-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name).apply { parentFile?.mkdirs() }
        val meal = NutritionMeal(title = "Migration fixture", text = "Исходный текст", createdAtMillis = 1, updatedAtMillis = 2)
        val payload = NutritionJson.meal(meal).toString()
        val mutationId = UUID.randomUUID().toString()
        val jobId = UUID.randomUUID().toString()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { legacy ->
            legacySchema.forEach { legacy.execSQL(it) }
            legacy.execSQL("INSERT INTO nutrition_records VALUES(?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>("local", "meal", meal.id, meal.date, payload, 3L, 7L, 1, 0, null))
            legacy.execSQL("INSERT INTO nutrition_records VALUES(?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>("firebase:other-fixture", "day", meal.date, meal.date, "{\"date\":\"${meal.date}\",\"complete\":true}", 2L, 5L, 0, 0, null))
            legacy.execSQL("INSERT INTO nutrition_outbox VALUES(?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(mutationId, "local", "meal", meal.id, 2L, 6L, 0, payload))
            legacy.execSQL("INSERT INTO nutrition_jobs VALUES(?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(jobId, "local", meal.id, 6L, "{\"text\":\"Pending fixture\"}", "running", 2, null, null))
            legacy.execSQL("INSERT INTO nutrition_cursors VALUES(?,?,?,?)",
                arrayOf<Any?>("local", 9L, 123L, "https://example.invalid/nutrition"))
            legacy.version = 1
        }
        val database = Room.databaseBuilder(context, NutritionDatabase::class.java, name)
            .addMigrations(NutritionDatabase.MIGRATION_1_2).build()
        try {
            val dao = database.dao()
            val record = requireNotNull(dao.record("local", "meal", meal.id))
            assertEquals(payload, record.payloadJson)
            assertEquals(3L, record.revision)
            assertEquals(7L, record.localGeneration)
            assertEquals(7L, record.editGeneration)
            assertTrue(record.dirty)
            assertFalse(record.deleted)
            assertEquals(5L, dao.records("firebase:other-fixture").single().editGeneration)
            assertEquals(1, dao.records("local").size)
            val pending = requireNotNull(dao.mutation("local", "meal", meal.id))
            assertEquals(mutationId, pending.mutationId)
            assertEquals(payload, pending.payloadJson)
            assertEquals(6L, pending.localGeneration)
            assertEquals(2L, pending.baseRevision)
            val job = dao.mealJobs("local", meal.id).single()
            assertEquals(jobId, job.id)
            assertEquals("running", job.status)
            assertEquals(6L, job.mealGeneration)
            assertEquals(2, job.attempts)
            assertEquals(9L, dao.cursor("local")?.cursor)
        } finally {
            database.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun repositorySavesEditedPortionAfterAnArchiveReceiptArrives() = runBlocking {
        withIsolatedDatabase { database ->
            val repository = NutritionRepository(context, database)
            val original = repository.saveMeal(NutritionMeal(title = "CAS fixture", text = "original",
                items = listOf(NutritionItem(name = "CAS fixture item", quantity = 100.0)),
                photos = listOf(NutritionPhoto(sha256 = "a".repeat(64)))))
            val owner = requireNotNull(original.localOwnerId)
            val before = requireNotNull(database.dao().record(owner, "meal", original.id))
            val archived = original.copy(photos = original.photos.map { it.copy(archivePath = "archive/verified.jpg", archiveStatus = "archived") })
            val archivedJson = NutritionJson.meal(archived).toString()
            database.dao().putRecord(before.copy(payloadJson = archivedJson, localGeneration = before.localGeneration + 1,
                editGeneration = NutritionMealEdits.nextGeneration(before, "meal", before.id, archivedJson)))
            val saved = repository.saveMeal(original.copy(text = "edited draft",
                items = original.items.map { it.copy(quantity = 125.0) }))
            assertEquals("edited draft", saved.text)
            assertEquals(125.0, saved.items.single().quantity, 0.0)
            assertEquals("archived", saved.photos.single().archiveStatus)
            assertEquals("archive/verified.jpg", saved.photos.single().archivePath)
            assertEquals(original.localVersion + 1, saved.localVersion)
            assertEquals(before.localGeneration + 2, database.dao().record(owner, "meal", original.id)?.localGeneration)
        }
    }

    @Test fun repositoryRefusesStaleEditorAfterACompositionChange() = runBlocking {
        withIsolatedDatabase { database ->
            val repository = NutritionRepository(context, database)
            val original = repository.saveMeal(NutritionMeal(title = "CAS fixture",
                items = listOf(NutritionItem(name = "CAS fixture item", quantity = 100.0))))
            val owner = requireNotNull(original.localOwnerId)
            val before = requireNotNull(database.dao().record(owner, "meal", original.id))
            val changed = NutritionJson.meal(original.copy(items = original.items.map { it.copy(quantity = 250.0) })).toString()
            database.dao().putRecord(before.copy(payloadJson = changed, localGeneration = before.localGeneration + 1,
                editGeneration = NutritionMealEdits.nextGeneration(before, "meal", before.id, changed)))
            try {
                repository.saveMeal(original.copy(text = "stale draft"))
                fail("A real composition change must not be overwritten")
            } catch (error: NutritionFailure) {
                assertEquals("local_changed", error.code)
            }
            assertEquals(changed, database.dao().record(owner, "meal", original.id)?.payloadJson)
        }
    }

    private suspend fun withIsolatedDatabase(block: suspend (NutritionDatabase) -> Unit) {
        val name = "nutrition-cas-${UUID.randomUUID()}.db"
        val database = Room.databaseBuilder(context, NutritionDatabase::class.java, name)
            .addMigrations(NutritionDatabase.MIGRATION_1_2).build()
        try { block(database) } finally { database.close(); context.deleteDatabase(name) }
    }

    // Exact Room v1 DDL from the first nutrition release (6c80db8), including its identity hash.
    private val legacySchema = listOf(
        """CREATE TABLE IF NOT EXISTS `nutrition_records` (`ownerId` TEXT NOT NULL, `kind` TEXT NOT NULL, `id` TEXT NOT NULL, `day` TEXT NOT NULL, `payloadJson` TEXT NOT NULL, `revision` INTEGER NOT NULL, `localGeneration` INTEGER NOT NULL, `dirty` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, `conflictJson` TEXT, PRIMARY KEY(`ownerId`, `kind`, `id`))""",
        """CREATE INDEX IF NOT EXISTS `index_nutrition_records_ownerId_kind_day` ON `nutrition_records` (`ownerId`, `kind`, `day`)""",
        """CREATE TABLE IF NOT EXISTS `nutrition_outbox` (`mutationId` TEXT NOT NULL, `ownerId` TEXT NOT NULL, `kind` TEXT NOT NULL, `recordId` TEXT NOT NULL, `baseRevision` INTEGER NOT NULL, `localGeneration` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, `payloadJson` TEXT NOT NULL, PRIMARY KEY(`mutationId`))""",
        """CREATE UNIQUE INDEX IF NOT EXISTS `index_nutrition_outbox_ownerId_kind_recordId` ON `nutrition_outbox` (`ownerId`, `kind`, `recordId`)""",
        """CREATE TABLE IF NOT EXISTS `nutrition_cursors` (`ownerId` TEXT NOT NULL, `cursor` INTEGER NOT NULL, `lastSuccessMillis` INTEGER NOT NULL, `serverUrl` TEXT NOT NULL, PRIMARY KEY(`ownerId`))""",
        """CREATE TABLE IF NOT EXISTS `nutrition_jobs` (`id` TEXT NOT NULL, `ownerId` TEXT NOT NULL, `mealId` TEXT NOT NULL, `mealGeneration` INTEGER NOT NULL, `inputJson` TEXT NOT NULL, `status` TEXT NOT NULL, `attempts` INTEGER NOT NULL, `resultJson` TEXT, `error` TEXT, PRIMARY KEY(`id`))""",
        """CREATE INDEX IF NOT EXISTS `index_nutrition_jobs_ownerId_status` ON `nutrition_jobs` (`ownerId`, `status`)""",
        """CREATE TABLE IF NOT EXISTS `nutrition_food_cache` (`ownerId` TEXT NOT NULL, `foodId` TEXT NOT NULL, `name` TEXT NOT NULL, `json` TEXT NOT NULL, `cachedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`ownerId`, `foodId`))""",
        """CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)""",
        """INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '55ed9453c4119f7c9a95469d7089714e')"""
    )
}
