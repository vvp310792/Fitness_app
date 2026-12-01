package com.fitnessapp.summary.nutrition

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.fitnessapp.summary.FitnessSummaryApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

/** A dedicated queue; it never cancels or reconfigures workout/Firestore/MyNeuro jobs. */
class NutritionSyncCoordinator(context: Context, private val repository: NutritionRepository) {
    private val context = context.applicationContext
    private val work = WorkManager.getInstance(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var immediate: Job? = null
    private var previousOwner: String? = null
    private val mutableState = MutableStateFlow(NutritionSyncState(repository.owner.value))
    val state = mutableState.asStateFlow()

    init {
        repository.onChange = { enqueueNow() }
        scope.launch { repository.owner.collect { owner -> ownerChanged(owner) } }
    }

    @Synchronized
    fun ownerChanged(owner: String = repository.owner.value) {
        if (previousOwner != null && previousOwner != owner) {
            immediate?.cancel()
            work.cancelUniqueWork(nowName(previousOwner!!))
            work.cancelUniqueWork(periodicName(previousOwner!!))
        }
        previousOwner = owner
        mutableState.value = NutritionSyncState(owner)
        ensurePeriodic()
        enqueueNow()
    }

    fun ensurePeriodic() {
        if (!repository.canConnect()) return
        val owner = repository.owner.value
        val request = PeriodicWorkRequestBuilder<NutritionSyncWorker>(1, TimeUnit.HOURS)
            .setInputData(workDataOf(OWNER to owner))
            .setConstraints(connected)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInitialDelay(1, TimeUnit.HOURS).build()
        work.enqueueUniquePeriodicWork(periodicName(owner), ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Durable WorkManager retry exists before attempting the convenient immediate refresh. */
    @Synchronized
    fun enqueueNow() {
        val owner = repository.owner.value
        ensurePeriodic()
        if (repository.canConnect()) {
            val request = OneTimeWorkRequestBuilder<NutritionSyncWorker>()
                .setInputData(workDataOf(OWNER to owner)).setConstraints(connected)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            work.enqueueUniqueWork(nowName(owner), ExistingWorkPolicy.KEEP, request)
        }
        if (immediate?.isActive == true) return
        immediate = scope.launch {
            try { refresh(owner) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* State and durable queue already report the outcome. */ }
        }
    }

    suspend fun refresh(owner: String = repository.owner.value): NutritionSyncState = mutex.withLock {
        repository.requireOwner(owner)
        val pending = repository.pendingCount(owner)
        val last = repository.lastSuccess(owner)
        if (!repository.canConnect()) {
            val notice = if (owner == NutritionRepository.LOCAL_OWNER)
                "Дневник сохранён на устройстве. Для сервера войдите в аккаунт; локальные записи переносятся отдельно."
            else "Дневник сохранён на устройстве. Укажите HTTPS-адрес сервера питания."
            return@withLock NutritionSyncState(owner, pending = pending, lastSuccessMillis = last, notice = notice).also { mutableState.value = it }
        }
        mutableState.value = NutritionSyncState(owner, true, pending, last, "Синхронизация питания")
        try {
            repository.sync(owner)
            val recognized = repository.processRecognition(owner)
            var archiveNotice = ""
            try { repository.archivePhotos(owner) }
            catch (e: CancellationException) { throw e }
            catch (e: NutritionFailure) {
                if (e.code == "owner_changed") throw e
                archiveNotice = e.message ?: "Фотографии сохранены локально; архивирование будет повторено."
            }
            catch (_: Exception) {
                archiveNotice = "Не удалось подтвердить архив фотографий. Оригиналы сохранены на телефоне."
            }
            // Recognition and archive metadata are local edits too, so push them before declaring success.
            repository.sync(owner)
            repository.requireOwner(owner)
            if (recognized > 0) notifyReady()
            NutritionSyncState(owner, false, repository.pendingCount(owner), repository.lastSuccess(owner),
                if (archiveNotice.isBlank()) "Питание синхронизировано" else archiveNotice).also { mutableState.value = it }
        } catch (e: CancellationException) {
            if (repository.owner.value == owner) mutableState.value = NutritionSyncState(owner, pending = pending, lastSuccessMillis = last, notice = "Обработка продолжится при подключении")
            throw e
        } catch (e: Exception) {
            if (repository.owner.value == owner) {
                val failure = e as? NutritionFailure
                val message = failure?.message ?: "Не удалось обновить питание. Локальные записи сохранены."
                mutableState.value = NutritionSyncState(owner, pending = repository.pendingCount(owner), lastSuccessMillis = repository.lastSuccess(owner),
                    notice = if (failure?.retryable == true) message else "", error = if (failure?.retryable == true) null else message)
            }
            throw e
        }
    }

    private fun notifyReady() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Распознавание питания", NotificationManager.IMPORTANCE_DEFAULT))
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.putExtra("openNutrition", true) ?: return
        val pendingIntent = PendingIntent.getActivity(context, 812, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Распознавание еды готово")
            .setContentText("Откройте питание, проверьте состав и подтвердите порции.")
            .setAutoCancel(true).setContentIntent(pendingIntent).build()
        runCatching { manager.notify(812, notification) }
    }

    companion object {
        internal const val OWNER = "nutrition_owner"
        private const val CHANNEL = "nutrition-recognition"
        private val connected = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        private fun ownerKey(owner: String) = NutritionPhotos.sha256(owner.toByteArray()).take(24)
        private fun nowName(owner: String) = "nutrition-now-${ownerKey(owner)}"
        private fun periodicName(owner: String) = "nutrition-periodic-${ownerKey(owner)}"
    }
}

class NutritionSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? FitnessSummaryApp ?: return Result.failure()
        val owner = inputData.getString(NutritionSyncCoordinator.OWNER) ?: return Result.failure()
        if (app.nutritionRepository.owner.value != owner) return Result.success()
        return try {
            app.nutritionSync.refresh(owner)
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (app.nutritionRepository.owner.value != owner) Result.success()
            else if ((e as? NutritionFailure)?.retryable == true && runAttemptCount < 8) Result.retry()
            else Result.failure()
        }
    }
}
