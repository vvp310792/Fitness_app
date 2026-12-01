package com.fitnessapp.summary.nutrition

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.room.withTransaction
import com.fitnessapp.summary.sync.FirebaseSetup
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID

/** Local edits always finish first; only the background coordinator contacts bioinfo. */
@OptIn(ExperimentalCoroutinesApi::class)
class NutritionRepository(context: Context, private val database: NutritionDatabase = NutritionDatabase.getInstance(context),
                          private val adaptiveFitnessReader: (suspend (String, LocalDate) -> NutritionAdaptiveFitness)? = null) {
    private val context = context.applicationContext
    private val dao = database.dao()
    private val preferences = context.getSharedPreferences("nutrition_connection", Context.MODE_PRIVATE)
    private val auth: FirebaseAuth? get() = if (FirebaseSetup.isConfigured) FirebaseAuth.getInstance() else null
    private val ownerState = MutableStateFlow(currentOwnerId())
    val owner = ownerState.asStateFlow()
    val photos = NutritionPhotos(context)
    var onChange: () -> Unit = {}
    val serverUrl: String get() = preferences.getString("server_url", "") ?: ""
    private val deviceId: String = preferences.getString("device_id", null) ?: UUID.randomUUID().toString().also {
        preferences.edit().putString("device_id", it).apply()
    }
    private val authListener = FirebaseAuth.AuthStateListener { ownerState.value = currentOwnerId() }
    private val allRecords: Flow<List<NutritionRecord>> = owner.flatMapLatest { dao.observeRecords(it) }
        .map { rows -> rows.filter { it.ownerId == currentOwnerId() && it.ownerId == owner.value } }

    init { auth?.addAuthStateListener(authListener) }

    fun observeMeals(): Flow<List<NutritionMeal>> = allRecords.map { rows ->
        rows.filter { it.kind == "meal" && !it.deleted }.mapNotNull { row ->
            runCatching { localMeal(row) }.getOrNull()
        }.sortedWith(compareByDescending<NutritionMeal> { it.date }.thenByDescending { it.time })
    }
    fun observeDays(): Flow<List<NutritionDay>> = allRecords.map { rows ->
        rows.filter { it.kind == "day" && !it.deleted }.mapNotNull { runCatching { NutritionJson.day(JSONObject(it.payloadJson)) }.getOrNull() }
    }
    fun observeRecipes(): Flow<List<NutritionRecipe>> = allRecords.map { rows ->
        rows.filter { it.kind == "recipe" && !it.deleted }.mapNotNull { row ->
            runCatching { localRecipe(row) }.getOrNull()
        }.sortedBy { it.name.lowercase() }
    }
    fun observeProfile(): Flow<NutritionProfile> = allRecords.map { rows ->
        rows.firstOrNull { it.kind == "profile" && !it.deleted }?.let { runCatching { localProfile(it) }.getOrNull() }
            ?: NutritionProfile(localOwnerId = owner.value)
    }
    fun observeTargetDecisions(): Flow<List<NutritionTargetDecision>> = allRecords.map { rows ->
        rows.filter { it.kind == "target_decision" && !it.deleted }.mapNotNull {
            runCatching { NutritionAdaptiveJson.decision(JSONObject(it.payloadJson), it.id) }.getOrNull()
        }.sortedWith(compareByDescending<NutritionTargetDecision> { it.date }.thenByDescending { it.createdAtMillis })
    }
    fun observeConflicts(): Flow<List<NutritionConflict>> = allRecords.map { rows ->
        rows.filter { it.conflictJson != null }.map { row ->
            val title = runCatching { JSONObject(row.payloadJson).let { it.optString("title", it.optString("name", row.id)) } }.getOrDefault(row.id)
            NutritionConflict(row.kind, row.id, title)
        }
    }
    /** Corrupt or future-version records stay preserved and are visibly reported, never silently deleted. */
    fun observeProblems(): Flow<List<String>> = allRecords.map { rows -> rows.filterNot { it.deleted }.mapNotNull { row ->
        runCatching { validatePayload(row.kind, row.id, JSONObject(row.payloadJson)) }.exceptionOrNull()
            ?.let { "Запись ${row.kind}/${row.id.take(8)} не удалось прочитать. Исходные данные сохранены." }
    } }

    suspend fun setServerUrl(value: String) {
        val normalized = if (value.isBlank()) "" else NutritionApi.normalizeEndpoint(value)
        preferences.edit().putString("server_url", normalized).apply()
        onChange()
    }

    suspend fun getMeal(id: String): NutritionMeal? = ownerIO { capturedOwner ->
        dao.record(capturedOwner, "meal", id)?.takeUnless { it.deleted }?.let {
            requireOwner(capturedOwner); localMeal(it)
        }
    }

    suspend fun saveMeal(meal: NutritionMeal): NutritionMeal = ownerIO { capturedOwner ->
        val value = NutritionValidation.meal(meal.copy(updatedAtMillis = System.currentTimeMillis()))
        val saved = database.withTransaction {
            requireOwner(capturedOwner)
            val current = dao.record(capturedOwner, "meal", value.id)
            NutritionEditGuard.requireCurrent(capturedOwner, value, current)
            val merged = if (current == null) value else NutritionMealEdits.mergeArchive(value, localMeal(current))
            val oldDay = current?.day
            val updated = putPayload(capturedOwner, "meal", value.id, NutritionJson.meal(merged))
            invalidateCompleteDay(capturedOwner, value.date)
            if (!oldDay.isNullOrBlank() && oldDay != value.date) invalidateCompleteDay(capturedOwner, oldDay)
            if (value.status == "confirmed") {
                // Reconfirmed corrections update the user's remembered dish, never old diary snapshots.
                val name = value.title.takeUnless { it.trim().lowercase() in setOf("приём пищи", "прием пищи") }
                    ?: value.items.joinToString(", ") { it.name }.take(300)
                val recipeId = UUID.nameUUIDFromBytes(("confirmed:" + name.trim().lowercase()).toByteArray()).toString()
                val recipe = NutritionRecipe(recipeId, name, value.items, "Из подтверждённого дневника")
                val remembered = dao.record(capturedOwner, "recipe", recipeId)
                val matchingTemplate = dao.recipes(capturedOwner).any { record ->
                    runCatching {
                        val savedRecipe = NutritionJson.recipe(JSONObject(record.payloadJson), record.id)
                        savedRecipe.isTemplate && NutritionRecipes.normalizedName(savedRecipe.name) == NutritionRecipes.normalizedName(name)
                    }.getOrDefault(false)
                }
                // A manual template (including its tombstone) and an unreadable future snapshot are never overwritten.
                val mayRemember = remembered == null || runCatching {
                    !NutritionJson.recipe(JSONObject(remembered.payloadJson), remembered.id).isTemplate
                }.getOrDefault(false)
                if (mayRemember && !matchingTemplate) putPayload(capturedOwner, "recipe", recipe.id, NutritionJson.recipe(recipe))
            }
            localMeal(updated)
        }
        onChange()
        saved
    }

    suspend fun confirmMeal(id: String): NutritionMeal = saveMeal(requireNotNull(getMeal(id)).copy(status = "confirmed"))
    suspend fun deleteMeal(id: String) = delete("meal", id)
    suspend fun deleteRecipe(id: String) = delete("recipe", id)

    private suspend fun delete(kind: String, id: String) = ownerIO { capturedOwner ->
        database.withTransaction {
            requireOwner(capturedOwner)
            dao.record(capturedOwner, kind, id)?.let {
                dao.putRecord(it.copy(deleted = true, dirty = true, localGeneration = it.localGeneration + 1,
                    editGeneration = it.editGeneration + 1))
                if (kind == "meal") invalidateCompleteDay(capturedOwner, it.day)
            }
            if (kind == "meal") dao.mealJobs(capturedOwner, id).forEach { dao.putJob(it.copy(status = "cancelled")) }
        }
        onChange()
    }

    suspend fun setDayComplete(date: String, complete: Boolean) = ownerIO { capturedOwner ->
        LocalDate.parse(date)
        database.withTransaction { requireOwner(capturedOwner); putPayload(capturedOwner, "day", date, NutritionJson.day(NutritionDay(date, complete))) }
        onChange()
    }

    suspend fun getRecipe(id: String): NutritionRecipe? = ownerIO { capturedOwner ->
        dao.record(capturedOwner, "recipe", id)?.takeUnless { it.deleted }?.let { localRecipe(it) }
    }

    suspend fun saveRecipe(recipe: NutritionRecipe): NutritionRecipe = ownerIO { capturedOwner ->
        val value = NutritionValidation.recipe(recipe.copy(isTemplate = true))
        val saved = database.withTransaction {
            requireOwner(capturedOwner)
            NutritionEditGuard.requireCurrent(capturedOwner, value, dao.record(capturedOwner, "recipe", value.id))
            localRecipe(putPayload(capturedOwner, "recipe", value.id, NutritionJson.recipe(value)))
        }
        onChange()
        saved
    }

    /** Allocate only the persisted version that was shown, never a same-ID recipe from another owner. */
    suspend fun mealFromRecipe(recipe: NutritionRecipe, date: String = LocalDate.now().toString(), cookedGrams: Double? = null): NutritionMeal =
        ownerIO(recipe.localOwnerId ?: throw NutritionFailure("owner_changed", "Откройте сохранённый рецепт в исходном аккаунте.")) { capturedOwner ->
            database.withTransaction {
                requireOwner(capturedOwner)
                val row = dao.record(capturedOwner, "recipe", recipe.id)
                    ?: throw NutritionFailure("local_changed", "Рецепт больше недоступен. Откройте актуальный список рецептов.")
                NutritionEditGuard.requireCurrent(capturedOwner, recipe, row)
                if (localRecipe(row) != recipe) {
                    throw NutritionFailure("local_changed", "Рецепт изменился. Откройте сохранённую версию перед расчётом порции.")
                }
                require(recipe.name.length <= 300) { "Сократите название рецепта до 300 символов перед добавлением в дневник" }
                val items = if (recipe.yieldGrams != null) {
                    NutritionRecipes.itemsForPortion(recipe, requireNotNull(cookedGrams) { "Укажите массу съеденной порции готового блюда" })
                } else {
                    require(cookedGrams == null) { "Без измеренного готового выхода порцию нельзя пересчитать в граммах" }
                    recipe.items
                }
                val text = if (recipe.yieldGrams != null) {
                    NutritionRecipes.portionText(requireNotNull(cookedGrams), recipe.yieldGrams) +
                        recipe.notes.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty()
                } else ""
                NutritionMeal(date = date, title = recipe.name, text = text,
                    items = items.map { it.copy(id = UUID.randomUUID().toString()) }, localOwnerId = capturedOwner)
            }
        }

    suspend fun getProfile(): NutritionProfile = ownerIO { capturedOwner ->
        dao.record(capturedOwner, "profile", "default")?.takeUnless { it.deleted }?.let(::localProfile)
            ?: NutritionProfile(localOwnerId = capturedOwner)
    }

    suspend fun saveProfile(profile: NutritionProfile): NutritionProfile = ownerIO(profile.localOwnerId
        ?: throw NutritionFailure("owner_changed", "Откройте настройки в исходном аккаунте.")) { capturedOwner ->
        NutritionValidation.profile(profile)
        val saved = database.withTransaction {
            requireOwner(capturedOwner)
            NutritionEditGuard.requireCurrent(capturedOwner, profile, dao.record(capturedOwner, "profile", "default"))
            localProfile(putPayload(capturedOwner, "profile", "default", NutritionJson.profile(profile)))
        }
        onChange()
        saved
    }

    /** One local transaction applies exactly the reviewed step and appends its independent audit record. */
    suspend fun applyAdaptiveProposal(proposal: NutritionAdaptiveProposal, confirmedFingerprint: String): NutritionTargetDecision =
        ownerIO(proposal.ownerId) { capturedOwner ->
            if (confirmedFingerprint != proposal.decision.inputFingerprint) throw adaptiveChanged()
            val today = LocalDate.now()
            if (proposal.decision.date != today.toString()) throw adaptiveChanged()
            val fitness = adaptiveFitnessReader?.invoke(capturedOwner, today)
                ?: NutritionAdaptiveInputs.read(context as com.fitnessapp.summary.FitnessSummaryApp, capturedOwner, today)
            requireOwner(capturedOwner)
            val saved = database.withTransaction {
                requireOwner(capturedOwner)
                val profileRow = dao.record(capturedOwner, "profile", "default")
                NutritionEditGuard.requireCurrent(capturedOwner, proposal.profileSnapshot, profileRow)
                val profile = profileRow?.let(::localProfile) ?: NutritionProfile(localOwnerId = capturedOwner)
                if (profile != proposal.profileSnapshot || profileRow?.conflictJson != null) throw adaptiveChanged()
                val rows = dao.records(capturedOwner).filterNot { it.deleted }
                val meals = rows.filter { it.kind == "meal" }.map { NutritionJson.meal(JSONObject(it.payloadJson), it.id) }
                val days = rows.filter { it.kind == "day" }.map { NutritionJson.day(JSONObject(it.payloadJson)) }
                val history = rows.filter { it.kind == "target_decision" }.map { NutritionAdaptiveJson.decision(JSONObject(it.payloadJson), it.id) }
                if (rows.any { it.kind in setOf("meal", "day", "target_decision") && it.conflictJson != null }) throw adaptiveChanged()
                val current = NutritionAdaptive.evaluate(profile, NutritionAnalytics.days(meals, days), fitness, history, today, true)
                val checked = current.proposal ?: throw NutritionFailure("adaptation_unavailable", current.reasons.joinToString("\n").ifBlank { "Новый шаг не требуется." })
                if (current.fingerprint != confirmedFingerprint || checked.decision != proposal.decision) throw adaptiveChanged()
                if (dao.record(capturedOwner, "target_decision", checked.decision.id) != null) throw adaptiveChanged()
                val updated = NutritionValidation.profile(profile.copy(energyAdjustmentKcal = checked.decision.nextAdjustmentKcal))
                val audit = checked.decision.copy(createdAtMillis = System.currentTimeMillis())
                requireOwner(capturedOwner)
                putPayload(capturedOwner, "profile", "default", NutritionJson.profile(updated))
                putPayload(capturedOwner, "target_decision", audit.id, NutritionAdaptiveJson.decision(audit))
                requireOwner(capturedOwner)
                audit
            }
            onChange()
            saved
        }

    private fun adaptiveChanged() = NutritionFailure("review_changed",
        "Данные или настройки изменились после просмотра. Предложение не применено; проверьте новое основание и подтвердите его заново.")

    suspend fun importPhoto(uri: Uri): NutritionPhoto {
        val capturedOwner = owner.value
        val photo = photos.import(capturedOwner, uri)
        requireOwner(capturedOwner)
        return photo
    }

    suspend fun searchFoods(query: String): List<FoodReference> = ownerIO { capturedOwner ->
        require(query.trim().length in 1..200)
        if (serverUrl.isNotBlank() && capturedOwner != LOCAL_OWNER) {
            try {
                val results = api().foods(capturedOwner, query.trim())
                database.withTransaction {
                    requireOwner(capturedOwner)
                    results.forEach { dao.cacheFood(NutritionCachedFood(capturedOwner, it.id, it.name, NutritionJson.food(it).toString(), System.currentTimeMillis())) }
                }
                return@ownerIO results
            } catch (e: CancellationException) { throw e }
            catch (e: NutritionFailure) { if (!e.retryable) throw e }
        }
        requireOwner(capturedOwner)
        dao.cachedFoods(capturedOwner, query.trim()).map { NutritionJson.food(JSONObject(it.json)) }
    }

    /** Authenticated live catalog metadata; a failure must not be presented as an empty installed catalog. */
    suspend fun catalogStatus(): JSONObject = ownerIO { capturedOwner ->
        val response = api().catalogStatus(capturedOwner)
        requireOwner(capturedOwner)
        response
    }

    suspend fun requestRecognition(mealId: String, expectedOwner: String = owner.value) = ownerIO(expectedOwner) { capturedOwner ->
        database.withTransaction {
            requireOwner(capturedOwner)
            val row = requireNotNull(dao.record(capturedOwner, "meal", mealId)?.takeUnless { it.deleted })
            val meal = NutritionJson.meal(JSONObject(row.payloadJson), mealId)
            require(meal.text.isNotBlank() || meal.photos.isNotEmpty()) { "Добавьте текст или фотографию" }
            require(meal.photos.size <= 4) { "Для одного распознавания добавьте не больше четырёх фотографий" }
            dao.mealJobs(capturedOwner, mealId).filter { it.status in setOf("queued", "running", "review") }.forEach { dao.putJob(it.copy(status = "cancelled")) }
            val updated = putPayload(capturedOwner, "meal", mealId, NutritionJson.meal(meal.copy(recognitionState = "queued", recognitionMessage = "В очереди на распознавание")))
            invalidateCompleteDay(capturedOwner, meal.date)
            val recipes = dao.recipes(capturedOwner).filterNot { it.deleted }.mapNotNull {
                runCatching { NutritionJson.recipe(JSONObject(it.payloadJson), it.id) }.getOrNull()
            }
            val input = JSONObject().put("text", meal.text).put("photos", NutritionJson.array(meal.photos.map(NutritionJson::photo)))
                .put("hints", NutritionRecognitionHints.forRequest(meal.text, recipes))
            dao.putJob(NutritionJob(UUID.randomUUID().toString(), capturedOwner, mealId, updated.localGeneration, input.toString()))
        }
        onChange()
    }

    suspend fun applyRecognitionResult(mealId: String) = ownerIO { capturedOwner ->
        database.withTransaction {
            requireOwner(capturedOwner)
            val job = dao.mealJobs(capturedOwner, mealId).firstOrNull { it.status == "review" && it.resultJson != null }
                ?: throw IllegalArgumentException("Нет результата для применения")
            val current = requireNotNull(dao.record(capturedOwner, "meal", mealId)?.takeUnless { it.deleted })
            applyRecognition(current, job, JSONObject(job.resultJson!!))
        }
        onChange()
    }

    suspend fun resolveConflict(kind: String, id: String, keepLocal: Boolean) = ownerIO { capturedOwner ->
        database.withTransaction {
            requireOwner(capturedOwner)
            val current = requireNotNull(dao.record(capturedOwner, kind, id))
            val encoded = current.conflictJson ?: return@withTransaction
            val remote = if (encoded == "null") null else NutritionMerge.wireRecord(capturedOwner, JSONObject(encoded))
            if (keepLocal) dao.putRecord(current.copy(revision = remote?.revision ?: 0, dirty = true, conflictJson = null,
                localGeneration = current.localGeneration + 1, editGeneration = current.editGeneration + 1))
            else dao.putRecord(remote?.copy(localGeneration = current.localGeneration + 1, editGeneration = current.editGeneration + 1)
                ?: current.copy(dirty = false, deleted = true, conflictJson = null,
                    localGeneration = current.localGeneration + 1, editGeneration = current.editGeneration + 1))
            dao.mutation(capturedOwner, kind, id)?.let { dao.removeMutation(capturedOwner, it.mutationId) }
        }
        onChange()
    }

    /** Explicit user action: never runs merely because a different account signed in. */
    suspend fun copyLocalDiaryToCurrentAccount() = ownerIO { capturedOwner ->
        require(capturedOwner != LOCAL_OWNER) { "Сначала войдите в аккаунт" }
        val local = dao.records(LOCAL_OWNER).filterNot { it.deleted }
        for (row in local.filter { it.kind == "meal" }) {
            for (photo in NutritionJson.meal(JSONObject(row.payloadJson), row.id).photos) {
                requireOwner(capturedOwner)
                if (photos.exists(LOCAL_OWNER, photo)) photos.copyToOwner(LOCAL_OWNER, capturedOwner, photo)
            }
        }
        database.withTransaction {
            requireOwner(capturedOwner)
            for (row in local) {
                require(dao.record(capturedOwner, row.kind, row.id) == null) { "Запись уже есть в аккаунте: сначала разрешите совпадение" }
                // Existing local entries remain as a separate copy, never removed on sign-in.
                val payload = if (row.kind == "meal") {
                    val meal = NutritionJson.meal(JSONObject(row.payloadJson), row.id)
                    // A model job belongs to the original owner and is never transferred implicitly.
                    NutritionJson.meal(meal.copy(recognitionState = "none", recognitionMessage = "",
                        photos = meal.photos.map { it.copy(archiveStatus = "pending", archivePath = null) })).toString()
                } else row.payloadJson
                dao.putRecord(row.copy(ownerId = capturedOwner, revision = 0, dirty = true, conflictJson = null, payloadJson = payload))
            }
        }
        onChange()
    }

    /** Capture identity before dispatch; callbacks cannot switch users while waiting for the IO executor. */
    private suspend fun <T> ownerIO(expectedOwner: String = owner.value, action: suspend (String) -> T): T =
        withContext(Dispatchers.IO) {
            requireOwner(expectedOwner)
            val result = action(expectedOwner)
            requireOwner(expectedOwner)
            result
        }

    internal fun requireOwner(expected: String) {
        if (owner.value != expected || currentOwnerId() != expected) throw NutritionFailure("owner_changed", "Аккаунт изменился; операция остановлена")
    }
    internal fun canConnect(): Boolean = serverUrl.isNotBlank() && owner.value != LOCAL_OWNER
    internal suspend fun pendingCount(capturedOwner: String): Int = dao.records(capturedOwner).count { it.dirty }
    internal suspend fun lastSuccess(capturedOwner: String): Long? = dao.cursor(capturedOwner)?.lastSuccessMillis?.takeIf { it > 0 }

    internal suspend fun sync(capturedOwner: String) = withContext(Dispatchers.IO) {
        requireOwner(capturedOwner)
        val endpoint = serverUrl
        val api = api()
        database.withTransaction {
            requireOwner(capturedOwner)
            val cursor = dao.cursor(capturedOwner)
            if (cursor != null && cursor.serverUrl != endpoint) {
                dao.clearOutbox(capturedOwner)
                dao.records(capturedOwner).forEach { dao.putRecord(it.copy(revision = 0, dirty = true, conflictJson = null)) }
                dao.putCursor(NutritionCursor(capturedOwner, serverUrl = endpoint))
            } else if (cursor == null) dao.putCursor(NutritionCursor(capturedOwner, serverUrl = endpoint))
        }
        repeat(20) {
            requireOwner(capturedOwner)
            val sent = database.withTransaction {
                requireOwner(capturedOwner)
                for (row in dao.dirty(capturedOwner)) {
                    if (dao.mutation(capturedOwner, row.kind, row.id) == null) dao.addMutation(NutritionMutation(
                        UUID.randomUUID().toString(), capturedOwner, row.kind, row.id, row.revision, row.localGeneration, row.deleted, row.payloadJson
                    ))
                }
                NutritionSyncLimits.batch(dao.outbox(capturedOwner))
            }
            val cursor = dao.cursor(capturedOwner)?.cursor ?: 0
            val request = JSONObject().put("deviceId", deviceId).put("cursor", cursor).put("mutations", NutritionJson.array(sent.map { m ->
                JSONObject().put("mutationId", m.mutationId).put("kind", m.kind).put("id", m.recordId)
                    .put("baseRevision", m.baseRevision).put("deleted", m.deleted).put("payload", JSONObject(m.payloadJson))
            }))
            val reply = api.sync(capturedOwner, request)
            requireOwner(capturedOwner)
            require(serverUrl == endpoint) { "Адрес сервера изменился" }
            database.withTransaction {
                requireOwner(capturedOwner)
                val sentById = sent.associateBy { it.mutationId }
                val acknowledgedIds = NutritionJson.objects(reply.optJSONArray("applied")).map { it.getString("mutationId") } +
                    NutritionJson.objects(reply.optJSONArray("conflicts")).map { it.getString("mutationId") }
                require(acknowledgedIds.size == acknowledgedIds.distinct().size && acknowledgedIds.toSet() == sentById.keys) {
                    "Сервер подтвердил не весь пакет. Локальная очередь сохранена."
                }
                for (ack in NutritionJson.objects(reply.optJSONArray("applied"))) {
                    val m = requireNotNull(sentById[ack.getString("mutationId")])
                    val current = requireNotNull(dao.record(capturedOwner, m.kind, m.recordId))
                    val remote = NutritionMerge.wireRecord(capturedOwner, ack.getJSONObject("record"))
                    dao.putRecord(NutritionMerge.acknowledge(current, m, remote))
                    dao.removeMutation(capturedOwner, m.mutationId)
                }
                for (conflict in NutritionJson.objects(reply.optJSONArray("conflicts"))) {
                    val m = requireNotNull(sentById[conflict.getString("mutationId")])
                    val current = requireNotNull(dao.record(capturedOwner, m.kind, m.recordId))
                    val remote = conflict.optJSONObject("record")
                    if (remote != null) {
                        val validated = NutritionMerge.wireRecord(capturedOwner, remote)
                        require(validated.kind == m.kind && validated.id == m.recordId)
                    }
                    dao.putRecord(current.copy(conflictJson = remote?.toString() ?: "null"))
                    dao.removeMutation(capturedOwner, m.mutationId)
                }
                for (change in NutritionJson.objects(reply.optJSONArray("changes"))) {
                    val remote = NutritionMerge.wireRecord(capturedOwner, change)
                    val current = dao.record(capturedOwner, remote.kind, remote.id)
                    dao.putRecord(NutritionMerge.receive(current, remote, change.toString()))
                }
                val nextCursor = reply.getLong("cursor")
                require(nextCursor >= cursor)
                dao.putCursor(NutritionCursor(capturedOwner, nextCursor, System.currentTimeMillis(), endpoint))
            }
            if (!reply.optBoolean("hasMore", false) && dao.outbox(capturedOwner).isEmpty() && dao.dirty(capturedOwner).isEmpty()) return@withContext
        }
        throw NutritionFailure("more_sync", "Остались записи для следующей синхронизации", true)
    }

    internal suspend fun processRecognition(capturedOwner: String): Int = withContext(Dispatchers.IO) {
        var completed = 0
        for (originalJob in dao.jobs(capturedOwner)) {
            requireOwner(capturedOwner)
            val job = database.withTransaction {
                requireOwner(capturedOwner)
                val latest = dao.mealJobs(capturedOwner, originalJob.mealId).firstOrNull { it.id == originalJob.id }
                if (latest?.status !in setOf("queued", "running")) return@withTransaction null
                val row = dao.record(capturedOwner, "meal", originalJob.mealId)
                if (row == null || row.deleted) {
                    dao.putJob(latest!!.copy(status = "cancelled"))
                    return@withTransaction null
                }
                latest!!.copy(status = "running", attempts = latest.attempts + 1).also { dao.putJob(it) }
            } ?: continue
            try {
                val input = JSONObject(job.inputJson)
                val images = JSONArray()
                for (photo in NutritionJson.objects(input.optJSONArray("photos")).map(NutritionJson::photo)) {
                    requireOwner(capturedOwner)
                    images.put(photos.recognitionImage(capturedOwner, photo))
                }
                val request = JSONObject().put("requestId", job.id).put("text", input.optString("text", "")).put("images", images)
                input.optJSONObject("hints")?.let { request.put("hints", it) }
                val reply = api().recognize(capturedOwner, request)
                require(reply.getString("requestId") == job.id)
                database.withTransaction {
                    requireOwner(capturedOwner)
                    val latestJob = dao.mealJobs(capturedOwner, job.mealId).firstOrNull { it.id == job.id }
                    val current = dao.record(capturedOwner, "meal", job.mealId)
                    if (latestJob?.status == "cancelled" || current == null || current.deleted) {
                        dao.putJob(job.copy(status = "cancelled", resultJson = reply.toString()))
                    } else if (current.localGeneration == job.mealGeneration) {
                        applyRecognition(current, job, reply)
                    } else {
                        dao.putJob(job.copy(status = "review", resultJson = reply.toString()))
                        val meal = NutritionJson.meal(JSONObject(current.payloadJson), current.id)
                        putPayload(capturedOwner, "meal", current.id, NutritionJson.meal(meal.copy(recognitionState = "review",
                            recognitionMessage = "Результат готов. Вы изменили запись во время распознавания; примените результат вручную.")))
                    }
                }
                completed++
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                requireOwner(capturedOwner)
                val transient = (e as? NutritionFailure)?.retryable == true
                val message = (e as? NutritionFailure)?.message ?: "Не удалось обработать снимок. Проверьте данные и попробуйте снова."
                database.withTransaction {
                    requireOwner(capturedOwner)
                    val latestJob = dao.mealJobs(capturedOwner, job.mealId).firstOrNull { it.id == job.id }
                    if (latestJob?.status != "cancelled") {
                        var generation = job.mealGeneration
                        dao.record(capturedOwner, "meal", job.mealId)?.takeUnless { it.deleted }?.let { current ->
                            val meal = NutritionJson.meal(JSONObject(current.payloadJson), current.id)
                            val updated = putPayload(capturedOwner, "meal", current.id, NutritionJson.meal(meal.copy(
                                recognitionState = if (transient) "queued" else "error", recognitionMessage = message)))
                            if (current.localGeneration == job.mealGeneration) generation = updated.localGeneration
                        }
                        dao.putJob(job.copy(status = if (transient) "queued" else "failed", error = message, mealGeneration = generation))
                    }
                }
                if (transient) throw e
            }
        }
        completed
    }

    private suspend fun applyRecognition(current: NutritionRecord, job: NutritionJob, response: JSONObject) {
        val meal = NutritionJson.meal(JSONObject(current.payloadJson), current.id)
        val candidates = NutritionJson.objects(response.getJSONArray("items")).map(NutritionJson::item)
        val title = response.optString("title", meal.title)
        val recipes = dao.recipes(current.ownerId).filterNot { it.deleted }.mapNotNull {
            runCatching { NutritionJson.recipe(JSONObject(it.payloadJson), it.id) }.getOrNull()
        }
        val remembered = NutritionRecognitionHints.matching(title + " " + candidates.joinToString(" ") { it.name }, recipes).firstOrNull()
        val messages = NutritionJson.strings(response.optJSONArray("warnings")) + listOfNotNull(remembered?.let {
            "Похоже на ваше блюдо «${it.name}». Оно доступно в «Моих блюдах»; проверьте состав и новую порцию."
        })
        val updated = meal.copy(title = title, status = "draft", items = candidates,
            recognitionState = "ready", recognitionMessage = messages.joinToString("\n").take(4000))
        NutritionValidation.meal(updated)
        putPayload(current.ownerId, "meal", current.id, NutritionJson.meal(updated))
        dao.putJob(job.copy(status = "done", resultJson = response.toString(), error = null))
    }

    internal suspend fun archivePhotos(capturedOwner: String) = withContext(Dispatchers.IO) {
        for (record in dao.records(capturedOwner).filter { it.kind == "meal" && !it.deleted }) {
            requireOwner(capturedOwner)
            val meal = NutritionJson.meal(JSONObject(record.payloadJson), record.id)
            for (photo in meal.photos.filter { it.archiveStatus != "archived" && photos.exists(capturedOwner, it) }) {
                val bytes = photos.original(capturedOwner, photo)
                val reply = api().archive(capturedOwner, JSONObject().put("photoId", photo.id).put("date", meal.date)
                    .put("sha256", photo.sha256).put("mimeType", photo.mimeType).put("data", Base64.encodeToString(bytes, Base64.NO_WRAP)))
                require(reply.getString("photoId") == photo.id && reply.getString("sha256") == photo.sha256 && reply.getString("status") == "archived")
                database.withTransaction {
                    requireOwner(capturedOwner)
                    val current = dao.record(capturedOwner, "meal", meal.id)?.takeUnless { it.deleted } ?: return@withTransaction
                    val latest = NutritionJson.meal(JSONObject(current.payloadJson), meal.id)
                    val references = latest.photos.map { if (it.id == photo.id && it.sha256 == photo.sha256)
                        it.copy(archivePath = reply.getString("archivePath"), archiveStatus = "archived") else it }
                    putPayload(capturedOwner, "meal", meal.id, NutritionJson.meal(latest.copy(photos = references)))
                }
            }
        }
    }

    private suspend fun putPayload(owner: String, kind: String, id: String, payload: JSONObject): NutritionRecord {
        validatePayload(kind, id, payload)
        val encoded = payload.toString()
        NutritionSyncLimits.requireSnapshotFits(encoded)
        val current = dao.record(owner, kind, id)
        val row = NutritionRecord(owner, kind, id, payload.optString("date", ""), encoded, current?.revision ?: 0,
            (current?.localGeneration ?: 0) + 1, dirty = true, deleted = false, conflictJson = current?.conflictJson,
            editGeneration = NutritionMealEdits.nextGeneration(current, kind, id, encoded))
        dao.putRecord(row)
        return row
    }
    private fun localMeal(row: NutritionRecord): NutritionMeal = NutritionJson.meal(JSONObject(row.payloadJson), row.id)
        .copy(localVersion = row.editGeneration, localOwnerId = row.ownerId)
    private fun localRecipe(row: NutritionRecord): NutritionRecipe = NutritionJson.recipe(JSONObject(row.payloadJson), row.id)
        .copy(localVersion = row.editGeneration, localOwnerId = row.ownerId)
    private fun localProfile(row: NutritionRecord): NutritionProfile = NutritionJson.profile(JSONObject(row.payloadJson))
        .copy(localVersion = row.editGeneration, localOwnerId = row.ownerId)
    private suspend fun invalidateCompleteDay(owner: String, date: String) {
        val day = dao.record(owner, "day", date)?.takeUnless { it.deleted } ?: return
        if (NutritionJson.day(JSONObject(day.payloadJson)).complete) {
            putPayload(owner, "day", date, NutritionJson.day(NutritionDay(date, false)))
        }
    }
    private fun validatePayload(kind: String, id: String, payload: JSONObject) {
        require(id.isNotBlank() && id.length <= 128)
        when (kind) {
            "meal" -> NutritionJson.meal(payload, id)
            "day" -> { require(id == payload.getString("date")); LocalDate.parse(id) }
            "recipe" -> NutritionJson.recipe(payload, id)
            "profile" -> { require(id == "default"); NutritionJson.profile(payload) }
            "target_decision" -> NutritionAdaptiveJson.decision(payload, id)
            else -> error("Неизвестный тип записи")
        }
    }
    private fun api(): NutritionApi {
        if (serverUrl.isBlank()) throw NutritionFailure("server_not_configured", "Укажите HTTPS-адрес сервера питания")
        return NutritionApi(serverUrl, ::token, ::requireOwner)
    }
    private suspend fun token(owner: String): String {
        requireOwner(owner)
        val user = auth?.currentUser ?: throw NutritionFailure("sign_in_required", "Войдите в аккаунт для связи с сервером")
        val result = try { user.getIdToken(false).await().token }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                requireOwner(owner)
                throw NutritionFailure("auth_unavailable", "Не удалось подтвердить вход. Повторим при восстановлении связи.", true)
            } ?: throw NutritionFailure("auth_failed", "Не удалось подтвердить вход", true)
        requireOwner(owner)
        return result
    }
    private fun currentOwnerId(): String = auth?.currentUser?.uid?.let { "firebase:$it" } ?: LOCAL_OWNER
    companion object { const val LOCAL_OWNER = "local" }
}
