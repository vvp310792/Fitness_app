package com.fitnessapp.summary

import android.app.Application
import com.fitnessapp.summary.analytics.HeartRateZoneStore
import com.fitnessapp.summary.data.AppDatabase
import com.fitnessapp.summary.debug.AppLog
import com.fitnessapp.summary.data.SummaryRepository
import com.fitnessapp.summary.data.WorkoutRepository
import com.fitnessapp.summary.garmin.GarminApiClient
import com.fitnessapp.summary.garmin.GarminHistoryStore
import com.fitnessapp.summary.garmin.GarminAuthClient
import com.fitnessapp.summary.garmin.GarminSyncManager
import com.fitnessapp.summary.garmin.GarminTokenStore
import com.fitnessapp.summary.garmin.GarminWeightUploader
import com.fitnessapp.summary.scale.ScaleSyncManager
import com.fitnessapp.summary.scale.ZeppApiClient
import com.fitnessapp.summary.scale.ZeppAuthClient
import com.fitnessapp.summary.scale.ZeppTokenStore
import com.fitnessapp.summary.health.HealthConnectManager
import com.fitnessapp.summary.googlefit.FitImportManager
import com.fitnessapp.summary.strava.StravaImportManager
import com.fitnessapp.summary.strength.StrengthImportManager
import com.fitnessapp.summary.health.HealthConnectScaleReader
import com.fitnessapp.summary.health.HealthConnectReader
import com.fitnessapp.summary.health.HealthSyncManager
import com.fitnessapp.summary.sync.AuthManager
import com.fitnessapp.summary.sync.CloudLog
import com.fitnessapp.summary.sync.CloudMirror
import com.fitnessapp.summary.sync.FirebaseSetup
import com.fitnessapp.summary.sync.FirestoreSyncManager
import com.fitnessapp.summary.sync.InboxApplier
import com.fitnessapp.summary.sync.UnifiedFitnessRead
import com.fitnessapp.summary.sync.SnapshotSyncCoordinator
import com.fitnessapp.summary.nutrition.NutritionRepository
import com.fitnessapp.summary.nutrition.NutritionSyncCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The app's whole object graph, wired by hand.
 *
 * No DI framework and no ViewModels - screens read Flows straight off these
 * repositories with `collectAsState`. Same deliberate simplification as the sibling
 * habits app: at one-developer scale the indirection costs more than it saves.
 *
 * Data flows one way: Health Connect -> Room -> UI, with Firestore mirroring Room
 * sideways to other devices. Nothing in the UI ever talks to Health Connect or
 * Firestore directly.
 */
class FitnessSummaryApp : Application() {

    val database: AppDatabase by lazy { AppDatabase.getInstance(this) }
    val unifiedRead: UnifiedFitnessRead by lazy { UnifiedFitnessRead(this) }
    val snapshotSync: SnapshotSyncCoordinator by lazy { SnapshotSyncCoordinator(this) }
    val nutritionRepository: NutritionRepository by lazy { NutritionRepository(this) }
    val nutritionSync: NutritionSyncCoordinator by lazy { NutritionSyncCoordinator(this, nutritionRepository) }

    val authManager: AuthManager by lazy { AuthManager(BuildConfig.GOOGLE_WEB_CLIENT_ID) }

    val syncManager: FirestoreSyncManager by lazy { FirestoreSyncManager(database) }

    /** Read-only copy of the whole database for the owner's PC scripts - see sync/CloudMirror.kt. */
    val cloudMirror: CloudMirror by lazy { CloudMirror(this, database) }

    /** The only way those scripts can change a row: a queue the phone reviews and applies. */
    val inboxApplier: InboxApplier by lazy {
        InboxApplier(database, cloudMirror) { strengthImport.importBackupBytes(it) }
    }

    /** Warnings and errors, straight to the cloud for the same scripts - see sync/CloudLog.kt. */
    val cloudLog: CloudLog by lazy { CloudLog(this) }

    val healthConnect: HealthConnectManager by lazy { HealthConnectManager(this) }

    private val healthReader: HealthConnectReader by lazy { HealthConnectReader(healthConnect) }

    val summaryRepository: SummaryRepository by lazy {
        SummaryRepository(
            database.dailySummaryDao(),
            database.workoutDao(),
            syncManager = syncManager,
            currentUid = { authManager.currentUser?.uid }
        )
    }

    val workoutRepository: WorkoutRepository by lazy {
        WorkoutRepository(
            database.workoutDao(),
            syncManager = syncManager,
            currentUid = { authManager.currentUser?.uid }
        )
    }

    val healthSync: HealthSyncManager by lazy {
        HealthSyncManager(
            context = this,
            healthConnect = healthConnect,
            reader = healthReader,
            summaryRepository = summaryRepository,
            workoutRepository = workoutRepository
        )
    }

    // Unofficial Garmin Connect access (Garmin's own scores: sleep score, HRV, readiness,
    // training status, Body Battery, stress... - see garmin/GarminAuthClient.kt for why
    // this exists alongside Health Connect rather than instead of it).
    val garminTokenStore: GarminTokenStore by lazy { GarminTokenStore(this) }
    val garminAuth: GarminAuthClient by lazy { GarminAuthClient(garminTokenStore) }
    private val garminApi: GarminApiClient by lazy { GarminApiClient(garminAuth) }
    val garminHistoryStore: GarminHistoryStore by lazy { GarminHistoryStore(this) }
    val garminSync: GarminSyncManager by lazy { GarminSyncManager(garminApi, database, garminHistoryStore) }

    // Smart-scale weigh-ins (scale/): primarily out of Health Connect, where Zepp Life
    // lands via Google Fit; optionally straight from the Zepp Life cloud. And the one
    // write this app makes to Garmin - pushing those weigh-ins in. See scale/ScaleSyncManager.kt.
    val zeppTokenStore: ZeppTokenStore by lazy { ZeppTokenStore(this) }
    val zeppAuth: ZeppAuthClient by lazy { ZeppAuthClient(zeppTokenStore) }
    private val zeppApi: ZeppApiClient by lazy { ZeppApiClient(zeppAuth) }
    val healthScaleReader: HealthConnectScaleReader by lazy { HealthConnectScaleReader(healthConnect) }
    private val garminWeightUploader: GarminWeightUploader by lazy { GarminWeightUploader(garminAuth) }
    val scaleSync: ScaleSyncManager by lazy {
        ScaleSyncManager(
            context = this,
            healthConnect = healthConnect,
            healthReader = healthScaleReader,
            zeppApi = zeppApi,
            zeppTokens = zeppTokenStore,
            garminAuth = garminAuth,
            garminApi = garminApi,
            uploader = garminWeightUploader,
            database = database
        )
    }

    /**
     * The user's own maximum heart rate, which every zone boundary on «Тренды» is a
     * percentage of. Not derived from anything else in the graph - see the store.
     */
    val heartRateZones: HeartRateZoneStore by lazy { HeartRateZoneStore(this) }

    /** Imported gym log - the only source the user feeds in by hand. See strength/. */
    val strengthImport: StrengthImportManager by lazy { StrengthImportManager(this, database) }

    /** Strava bulk export - the only source reaching back before the watch. See strava/. */
    val stravaImport: StravaImportManager by lazy { StravaImportManager(this, database) }

    /** Google Takeout archive - the days around the Strava sessions, for the years before the watch. */
    val fitImport: FitImportManager by lazy { FitImportManager(this, database) }

    // Недельный план — намерение, а не факт: вне Room, зеркала и метрик архива. См. plan/.
    val trainingPlan: com.fitnessapp.summary.plan.TrainingPlanRepository by lazy {
        val cache = com.fitnessapp.summary.plan.PlanCacheStore(com.fitnessapp.summary.plan.SharedPrefsPlanKeyValue(this))
        val legacy = getSharedPreferences("weekly_training_plan", MODE_PRIVATE)
        // Старую запись убираем только после переноса: нечитаемая или не перенесённая
        // остаётся на месте, чтобы ничего не потерять молча.
        if (runCatching { cache.migrateLegacy(legacy.getString("current", null)) }.getOrDefault(false)) {
            legacy.edit().remove("current").commit()
        }
        com.fitnessapp.summary.plan.TrainingPlanRepository(
            cache = cache,
            remote = if (FirebaseSetup.isConfigured) com.fitnessapp.summary.plan.FirestorePlanRemote() else null,
            currentUid = { if (FirebaseSetup.isConfigured) authManager.currentUser?.uid else null },
        )
    }

    private val appScope = CoroutineScope(Dispatchers.IO)
    private val trainingPlanScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * Launches work that MUST finish on an application-scoped coroutine rather than a
     * screen's `rememberCoroutineScope()`. A screen scope is cancelled the moment the
     * user navigates away, which would abort a sync halfway through a date range and
     * leave a partially written week behind.
     */
    fun launchPersistent(block: suspend () -> Unit) {
        appScope.launch { block() }
    }

    /** True once we've done the one-time "push everything local" for the current sign-in. */
    private var didInitialPush = false

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        // Local nutrition remains available before sign-in and without a configured server.
        nutritionSync.ensurePeriodic()

        // The same rule as the Health Connect purge below, for the Google Fit import: a day
        // whose only content is a calorie figure derived from the profile is not a day. An
        // earlier build stored 469 of them out of 2744, including a fake "history starts in
        // 2008". Unconditional and independent of the cloud - `fit_daily` never leaves this
        // phone, and an update must clear them without waiting for a re-import.
        appScope.launch {
            val removed = database.fitDayDao().deleteWithoutMeasurements()
            if (removed > 0) {
                AppLog.i("FitnessSummaryApp", "Google Fit: убрано дней без измерений (только калории): $removed")
            }
        }

        // Without a real Firebase project there's no cloud to listen to - skip the
        // auth wiring entirely rather than letting it fail repeatedly in the background.
        if (!FirebaseSetup.isConfigured) {
            AppLog.i("FitnessSummaryApp", "Firebase не настроен (заглушка google-services.json) - облако выключено")
            return
        }

        // Plan state mutations and sync completions share the main dispatcher.
        // The application owns the worker; navigating away cannot stop it.
        trainingPlanScope.launch {
            trainingPlan.runAutomaticSync()
        }
        trainingPlanScope.launch {
            authManager.authStateFlow().collect { trainingPlan.refresh() }
        }

        // A separate listener is not blocked by legacy mirror/upload work.
        appScope.launch {
            var previousUid = authManager.currentUser?.uid
            authManager.authStateFlow().collect { user ->
                val uid = user?.uid
                if (uid == null) {
                    if (previousUid != null) snapshotSync.cancelForSignOut()
                } else {
                    if (previousUid != null && previousUid != uid) snapshotSync.cancelForSignOut()
                    snapshotSync.ensurePeriodic()
                    if (previousUid != uid) snapshotSync.enqueueNow()
                }
                previousUid = uid
            }
        }

        appScope.launch {
            authManager.authStateFlow().collect { user ->
                if (user != null) {
                    AppLog.i("FitnessSummaryApp", "Вход выполнен (uid=${user.uid.take(6)}...), запускаю Firestore-синк")
                    syncManager.start(user.uid)
                    inboxApplier.start(user.uid)
                    cloudLog.start(user.uid)
                    if (!didInitialPush) {
                        didInitialPush = true
                        // Drops the days that hold no measurement at all - Health Connect's
                        // derived total-calories figure and nothing else. Three things about
                        // the placement, each of which would lose data if changed:
                        //
                        // - BEFORE the upload, never after: pushAll would otherwise send the
                        //   very rows about to be deleted straight back to the cloud;
                        // - AFTER the cloud's first snapshot has merged: a day blank on this
                        //   phone may be a real day on another, and deleting its document
                        //   before that copy arrives would destroy the only one there is.
                        //   Once merged, the local row is already the better of the two, so
                        //   what still matches is blank everywhere;
                        // - on every sign-in rather than once behind a flag: it is a scan
                        //   that finds nothing the moment the rows are gone, and leaving it
                        //   unconditional means a second device still on the old build
                        //   cannot quietly refill the cloud.
                        //
                        // The wait times out rather than blocking: if the snapshot never
                        // comes (offline, rules failure) the purge is skipped this run.
                        val merged = withTimeoutOrNull(PURGE_WAIT_MILLIS) {
                            syncManager.summariesMerged.first { it }
                        }
                        val purged = if (merged == null) {
                            AppLog.i(
                                "FitnessSummaryApp",
                                "Облако не ответило за ${PURGE_WAIT_MILLIS / 1000} с - чистку пустых дней пропускаю"
                            )
                            0
                        } else {
                            summaryRepository.purgeFabricatedDays()
                        }
                        if (purged > 0) {
                            AppLog.i(
                                "FitnessSummaryApp",
                                "Удалено дней без единого измерения (только производные калории): $purged"
                            )
                        }
                        // Uploads whatever was synced locally before this sign-in.
                        // Idempotent - every document id is a natural key.
                        syncManager.pushAll(user.uid)
                        // After the purge, so the mirror never carries the fabricated days.
                        cloudMirror.start(user.uid)
                    }
                } else {
                    AppLog.i("FitnessSummaryApp", "Вышли из аккаунта, останавливаю Firestore-синк")
                    syncManager.stop()
                    inboxApplier.stop()
                    cloudLog.stop()
                    cloudMirror.stop()
                    didInitialPush = false
                }
            }
        }
    }

    private companion object {
        /** How long the purge waits for the cloud's first snapshot before giving up on it. */
        const val PURGE_WAIT_MILLIS = 30_000L
    }
}
