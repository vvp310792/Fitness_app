package com.fitnessapp.summary.nutrition

import android.content.Context
import androidx.room.Dao
import androidx.room.ColumnInfo
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/** A separate database keeps food migrations independent of the historical workout archive. */
@Entity(tableName = "nutrition_records", primaryKeys = ["ownerId", "kind", "id"],
    indices = [Index(value = ["ownerId", "kind", "day"])])
data class NutritionRecord(
    val ownerId: String,
    val kind: String,
    val id: String,
    val day: String = "",
    val payloadJson: String,
    val revision: Long = 0,
    val localGeneration: Long = 1,
    val dirty: Boolean = true,
    val deleted: Boolean = false,
    val conflictJson: String? = null,
    /** Editor CAS changes only for meal content; transport generation still covers every mutation. */
    @ColumnInfo(defaultValue = "1") val editGeneration: Long = 1
)

/** Immutable until the server acknowledges it, including across process death. */
@Entity(tableName = "nutrition_outbox", indices = [Index(value = ["ownerId", "kind", "recordId"], unique = true)])
data class NutritionMutation(
    @PrimaryKey val mutationId: String,
    val ownerId: String,
    val kind: String,
    val recordId: String,
    val baseRevision: Long,
    val localGeneration: Long,
    val deleted: Boolean,
    val payloadJson: String
)

@Entity(tableName = "nutrition_cursors")
data class NutritionCursor(@PrimaryKey val ownerId: String, val cursor: Long = 0, val lastSuccessMillis: Long = 0, val serverUrl: String = "")

@Entity(tableName = "nutrition_jobs", indices = [Index(value = ["ownerId", "status"])])
data class NutritionJob(
    @PrimaryKey val id: String,
    val ownerId: String,
    val mealId: String,
    val mealGeneration: Long,
    val inputJson: String,
    val status: String = "queued",
    val attempts: Int = 0,
    val resultJson: String? = null,
    val error: String? = null
)

@Entity(tableName = "nutrition_food_cache", primaryKeys = ["ownerId", "foodId"])
data class NutritionCachedFood(val ownerId: String, val foodId: String, val name: String, val json: String, val cachedAtMillis: Long)

@Dao
interface NutritionDao {
    @Query("SELECT * FROM nutrition_records WHERE ownerId = :owner ORDER BY day DESC, id")
    fun observeRecords(owner: String): Flow<List<NutritionRecord>>

    @Query("SELECT * FROM nutrition_records WHERE ownerId = :owner ORDER BY day DESC, id")
    suspend fun records(owner: String): List<NutritionRecord>

    @Query("SELECT * FROM nutrition_records WHERE ownerId = :owner AND kind = 'recipe' ORDER BY id")
    suspend fun recipes(owner: String): List<NutritionRecord>

    @Query("SELECT * FROM nutrition_records WHERE ownerId = :owner AND kind = :kind AND id = :id")
    suspend fun record(owner: String, kind: String, id: String): NutritionRecord?

    @Query("SELECT * FROM nutrition_records WHERE ownerId = :owner AND dirty = 1 AND conflictJson IS NULL ORDER BY kind, id LIMIT 100")
    suspend fun dirty(owner: String): List<NutritionRecord>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRecord(record: NutritionRecord)

    @Query("SELECT * FROM nutrition_outbox WHERE ownerId = :owner ORDER BY mutationId LIMIT 100")
    suspend fun outbox(owner: String): List<NutritionMutation>

    @Query("SELECT * FROM nutrition_outbox WHERE ownerId = :owner AND kind = :kind AND recordId = :id")
    suspend fun mutation(owner: String, kind: String, id: String): NutritionMutation?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun addMutation(mutation: NutritionMutation)

    @Query("DELETE FROM nutrition_outbox WHERE ownerId = :owner AND mutationId = :mutationId")
    suspend fun removeMutation(owner: String, mutationId: String)

    @Query("DELETE FROM nutrition_outbox WHERE ownerId = :owner")
    suspend fun clearOutbox(owner: String)

    @Query("SELECT * FROM nutrition_cursors WHERE ownerId = :owner")
    suspend fun cursor(owner: String): NutritionCursor?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putCursor(cursor: NutritionCursor)

    @Query("SELECT * FROM nutrition_jobs WHERE ownerId = :owner AND status IN ('queued', 'running') ORDER BY rowid LIMIT 10")
    suspend fun jobs(owner: String): List<NutritionJob>

    @Query("SELECT * FROM nutrition_jobs WHERE ownerId = :owner AND mealId = :mealId ORDER BY rowid DESC")
    suspend fun mealJobs(owner: String, mealId: String): List<NutritionJob>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putJob(job: NutritionJob)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun cacheFood(food: NutritionCachedFood)

    @Query("SELECT * FROM nutrition_food_cache WHERE ownerId = :owner AND name LIKE '%' || :query || '%' ORDER BY cachedAtMillis DESC LIMIT 30")
    suspend fun cachedFoods(owner: String, query: String): List<NutritionCachedFood>
}

@Database(entities = [NutritionRecord::class, NutritionMutation::class, NutritionCursor::class, NutritionJob::class,
    NutritionCachedFood::class], version = 2, exportSchema = false)
abstract class NutritionDatabase : RoomDatabase() {
    abstract fun dao(): NutritionDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE nutrition_records ADD COLUMN editGeneration INTEGER NOT NULL DEFAULT 1")
                // Preserve any editor token saved before the upgrade. All existing payloads and jobs stay intact.
                db.execSQL("UPDATE nutrition_records SET editGeneration = localGeneration")
            }
        }

        @Volatile private var instance: NutritionDatabase? = null
        fun getInstance(context: Context): NutritionDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, NutritionDatabase::class.java, "nutrition.db")
                .addMigrations(MIGRATION_1_2)
                .build().also { instance = it }
        }
    }
}
