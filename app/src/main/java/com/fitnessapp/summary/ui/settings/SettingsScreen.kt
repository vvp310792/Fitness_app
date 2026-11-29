package com.fitnessapp.summary.ui.settings

import com.fitnessapp.summary.ui.components.positiveTextColor
import com.fitnessapp.summary.ui.components.warningTextColor
import com.fitnessapp.summary.ui.components.ExpandableSection
import com.fitnessapp.summary.ui.components.ConfirmAction
import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.fitnessapp.summary.BuildConfig
import com.fitnessapp.summary.FitnessSummaryApp
import com.fitnessapp.summary.analytics.HeartRateZone
import com.fitnessapp.summary.analytics.HeartRateZoneStore
import com.fitnessapp.summary.analytics.IntensityAnalytics
import com.fitnessapp.summary.analytics.ZoneLadders
import com.fitnessapp.summary.analytics.ZoneSource
import com.fitnessapp.summary.debug.AppLog
import com.fitnessapp.summary.export.DataExporter
import com.fitnessapp.summary.util.DownloadsWriter
import com.fitnessapp.summary.garmin.GarminLoginResult
import com.fitnessapp.summary.garmin.GarminSyncManager
import com.fitnessapp.summary.scale.ScaleSyncManager
import com.fitnessapp.summary.analytics.DistanceSport
import com.fitnessapp.summary.googlefit.FitImportManager
import com.fitnessapp.summary.strava.StravaImportManager
import com.fitnessapp.summary.strength.StrengthImportManager
import com.fitnessapp.summary.util.formatDayMonth
import com.fitnessapp.summary.scale.ZeppLoginResult
import com.fitnessapp.summary.health.HealthConnectManager
import com.fitnessapp.summary.health.HealthSyncManager
import com.fitnessapp.summary.sync.FirebaseSetup
import com.fitnessapp.summary.ui.components.Chip
import com.fitnessapp.summary.ui.components.InfoCard
import com.fitnessapp.summary.ui.components.StatRow
import com.fitnessapp.summary.ui.theme.metricPalette
import com.fitnessapp.summary.update.ApkInstaller
import com.fitnessapp.summary.update.UpdateCheckResult
import com.fitnessapp.summary.update.UpdateChecker
import com.fitnessapp.summary.util.formatDays
import com.fitnessapp.summary.util.formatDecimal
import com.fitnessapp.summary.util.garminSportName
import com.fitnessapp.summary.util.formatTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// The UI is Russian-only, so the month name is pinned to ru: with the device locale an
// English-language phone (and the CI emulator) showed "25 October" among Russian labels.
private val LAST_SYNC_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d MMMM, HH:mm", java.util.Locale("ru"))

@Composable
fun SettingsScreen(app: FitnessSummaryApp) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Text("Я",style=MaterialTheme.typography.headlineMedium) }
        item { AccountSection(app) }
        item { ServerSnapshotPanel(app) }
        item(key="connections") { ExpandableSection("Источники данных","Health Connect, Garmin, весы и синхронизация") {
            ExpandableSection("Разрешения Health Connect","Чтение и доступ к истории") { HealthConnectSection(app) }
            ExpandableSection("Обновление Health Connect","Локальные данные и отправка копии") { SyncSection(app) }
            ExpandableSection("Garmin Connect","Аккаунт и история часов") { GarminSection(app) }
            ExpandableSection("Весы Zepp Life","Подключение и измерения") { ScaleSection(app) }
        } }
        item(key="history") { ExpandableSection("Импорт истории","GymUp, Strava и Google Fit") {
            ExpandableSection("GymUp","Силовой журнал и подходы") { StrengthSection(app) }
            ExpandableSection("Strava","История занятий") { StravaSection(app) }
            ExpandableSection("Google Fit","История дневных показателей") { GoogleFitSection(app) }
        } }
        item(key="zones") { ExpandableSection("Пульсовые зоны","Настройки интенсивности тренировок") { HeartRateZoneSection(app) } }
        item(key="updates") { ExpandableSection("Обновления","Версия приложения и установка") { UpdateSection() } }
        item(key="diagnostics") { ExpandableSection("Диагностика и экспорт","Логи, экспорт и сведения о приложении") {
            ExpandableSection("Журнал ошибок","Последние события и полный файл диагностики") { LogsSection() }
            ExpandableSection("Экспорт данных","Файл содержит личные показатели; передавайте только доверенным получателям") { ExportSection(app) }
            ExpandableSection("О Fitness App","Источники, правила и ограничения") { AboutSection() }
        } }
    }
}

@Composable
private fun HealthConnectSection(app: FitnessSummaryApp) {
    val context = LocalContext.current
    val palette = metricPalette()

    // Bumped whenever something might have changed permissions, to force a re-read.
    // The permission state lives in another app, so there's nothing to observe - it
    // can only be polled at the moments it plausibly changed.
    var refreshKey by remember { mutableIntStateOf(0) }
    var granted by remember { mutableStateOf<Set<String>>(emptySet()) }
    val availability = remember(refreshKey) { app.healthConnect.availability() }

    LaunchedEffect(refreshKey, availability) {
        granted = app.healthConnect.grantedPermissions()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = app.healthConnect.requestPermissionsContract()
    ) {
        refreshKey++
        // A fresh grant is only useful once something has been read with it.
        app.launchPersistent {
            if (app.healthConnect.grantedPermissions().isNotEmpty()) {
                app.healthSync.backfill()
            }
        }
    }

    InfoCard(title = "Health Connect") {
        Text("Чтение измерений из приложений, передающих данные в Health Connect (например, Garmin Connect).",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)

        when (availability) {
            HealthConnectManager.Availability.NOT_INSTALLED -> {
                Text(
                    text = "Health Connect не найден на устройстве. На Android 13 и ниже его " +
                        "нужно установить отдельно, на Android 14+ он встроен в систему.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp)
                )
                Button(
                    onClick = {
                        try {
                            context.startActivity(app.healthConnect.installIntent())
                        } catch (e: ActivityNotFoundException) {
                            Toast.makeText(context, "Google Play недоступен", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    Text("Установить Health Connect")
                }
            }

            HealthConnectManager.Availability.UPDATE_REQUIRED -> {
                Text(
                    text = "Health Connect установлен, но устарел — обновите его в Google Play.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp)
                )
                Button(
                    onClick = {
                        try {
                            context.startActivity(app.healthConnect.installIntent())
                        } catch (e: ActivityNotFoundException) {
                            Toast.makeText(context, "Google Play недоступен", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    Text("Обновить")
                }
            }

            HealthConnectManager.Availability.AVAILABLE -> {
                val total = app.healthConnect.permissions.size
                Row(modifier = Modifier.padding(top = 10.dp)) {
                    Chip(
                        text = when {
                            granted.isEmpty() -> "Доступ не выдан"
                            granted.size < total -> "Выдано ${granted.size} из $total"
                            else -> "Доступ выдан полностью"
                        },
                        color = if (granted.size == total) palette.distance else palette.calories
                    )
                }

                // These two are named individually because their absence is invisible in
                // the data: without «прошлые данные» Health Connect silently answers with
                // the last 30 days no matter what range is asked for, and without «в фоне»
                // every read throws the moment the app leaves the screen. Both used to be
                // missing here AND from the request, and together they are why years of
                // "history" turned out to be one derived number.
                val historyGranted = app.healthConnect.historyPermission in granted
                val backgroundGranted = app.healthConnect.backgroundPermission in granted
                if (!historyGranted || !backgroundGranted) {
                    Text(buildList {
                        if (!historyGranted) add("История: доступ ограничен")
                        if (!backgroundGranted) add("Фоновое чтение: не разрешено")
                    }.joinToString(" · "),style=MaterialTheme.typography.bodyMedium,
                        color=warningTextColor(),modifier=Modifier.padding(top=6.dp))
                    ExpandableSection("Что ограничено","Как разрешения влияют на полноту данных") {
                        if (!historyGranted) Text("Без доступа к прошлым данным Health Connect может возвращать только последние 30 дней.")
                        if (!backgroundGranted) Text("Без фонового чтения загрузка истории может прерваться после выхода с экрана.")
                    }
                }

                if (granted.size < total) {
                    Button(
                        onClick = { permissionLauncher.launch(app.healthConnect.permissions) },
                        modifier = Modifier.padding(top = 8.dp)
                    ) {
                        Text(if (granted.isEmpty()) "Разрешить чтение" else "Выдать остальные")
                    }
                    Text(
                        text = "Если окно с разрешениями больше не появляется, Android их " +
                            "заблокировал — выдайте доступ прямо в настройках Health Connect.",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }

                TextButton(
                    onClick = {
                        try {
                            context.startActivity(app.healthConnect.settingsIntent(context))
                        } catch (e: ActivityNotFoundException) {
                            Toast.makeText(
                                context,
                                "Не удалось открыть настройки Health Connect",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        refreshKey++
                    }
                ) {
                    Text("Открыть настройки Health Connect")
                }
            }
        }
    }
}

// FlowRow is still marked experimental in Compose Foundation, same as on «Тренды».
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyncSection(app: FitnessSummaryApp) {
    val syncState by app.healthSync.state.collectAsState()
    val palette = metricPalette()
    // Forgetting the depth changes nothing the sync state can report, so the frontier line
    // below would keep showing the date that was just erased until the next run.
    var forgetKey by remember { mutableIntStateOf(0) }

    InfoCard(title = "Синхронизация") {
        val lastSync = app.healthSync.lastSyncMillis
        StatRow(
            label = "Последняя",
            value = if (lastSync > 0L) {
                LAST_SYNC_FORMAT.format(Instant.ofEpochMilli(lastSync).atZone(ZoneId.systemDefault()))
            } else {
                "ещё не было"
            }
        )

        when (val state = syncState) {
            is HealthSyncManager.State.Running -> {
                // The window counter alone reads as the same thirty days on every window of
                // the history walk - which is precisely what the walk used to be. When the
                // run knows where it is in the whole walk, that is what gets said.
                Text(
                    text = state.note.ifEmpty { "Читаю день ${state.done + 1} из ${state.total}..." },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
                LinearProgressIndicator(
                    progress = {
                        if (state.total == 0) 0f else state.done.toFloat() / state.total
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                )
            }

            is HealthSyncManager.State.Success -> {
                Text(
                    text = "Обновлено дней: ${state.daysWritten}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = positiveTextColor(),
                    modifier = Modifier.padding(top = 6.dp)
                )
            }

            is HealthSyncManager.State.Failed -> {
                Text(
                    text = state.reason,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }

            HealthSyncManager.State.Idle -> Unit
        }

        // Recomputed whenever the sync state changes, so the depth reached updates as soon
        // as a run ends. This is the answer to "did pressing it again do anything" - and
        // while the walk restarted from today every time, the honest answer was no.
        val frontier = remember(syncState, forgetKey) { app.healthSync.historyProgress() }
        frontier.oldestCovered?.let { oldest ->
            Text(
                text = if (frontier.complete) {
                    "История пройдена до конца: глубже $oldest Health Connect ничего не отдаёт."
                } else {
                    "История прочитана до $oldest — следующее нажатие «Вся история» продолжит отсюда, а не с сегодняшнего дня."
                },
                style = MaterialTheme.typography.labelMedium,
                color = positiveTextColor(),
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        val running = syncState is HealthSyncManager.State.Running

        // Three labels no longer fit one line on a phone, and a plain Row pushes the last
        // one off the right edge instead of wrapping - it simply stops being reachable.
        // Same fix as the period chips on «Тренды».
        FlowRow(
            modifier = Modifier.padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { app.launchPersistent { app.healthSync.syncRecent() } },
                enabled = !running
            ) {
                Text("Обновить")
            }
            OutlinedButton(
                onClick = { app.launchPersistent { app.healthSync.backfill() } },
                enabled = !running
            ) {
                Text("Загрузить историю")
            }
            OutlinedButton(
                onClick = { app.launchPersistent { app.healthSync.syncAllHistory() } },
                enabled = !running
            ) {
                Text("Вся история")
            }
        }
        Text(
            text = "«Обновить» перечитывает последние ${HealthSyncManager.DEFAULT_RECENT_DAYS} дней — " +
                "часы нередко досылают вчерашние данные позже. «Загрузить историю» берёт " +
                "${HealthSyncManager.DEFAULT_BACKFILL_DAYS} дней назад, «Вся история» идёт " +
                "назад окнами по месяцу, пока данные не кончатся — это долго, но пройденная " +
                "глубина запоминается: прерванная загрузка продолжается с того же места, " +
                "можно просто нажать ещё раз.\n\n" +
                "День, о котором Garmin не знает ничего, читается без фильтра по источнику — " +
                "шаги и пульс с телефона за годы до часов это единственная запись того " +
                "времени, какая вообще есть. Откуда они, написано на карточке дня. Там, где " +
                "Garmin день знает, посторонние источники по-прежнему не читаются: иначе " +
                "шаги телефона легли бы поверх часовых.",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp)
        )

        // The escape hatch for a frontier that is now wrong: a newly installed Google Fit,
        // or history the provider only started handing out later. Without it "глубже ничего
        // нет" would be a verdict nobody could ever ask the app to re-check.
        if (frontier.oldestCovered != null) {
            ConfirmAction("Перечитать историю с начала","Сбросить прогресс чтения?",
                "Сохранённые измерения не удаляются. Следующая полная синхронизация снова проверит всю доступную историю.","Сбросить",enabled=!running) {
                app.healthSync.forgetHistoryDepth();forgetKey++
            }
        }
    }
}

private enum class GarminUiState { LOGGED_OUT, ENTERING_MFA, LOGGED_IN }

/**
 * Login for the unofficial Garmin Connect client (garmin/GarminAuthClient.kt) - the
 * only way to get Stress and Body Battery into this app, since Health Connect never
 * carries them (see CLAUDE.md). Deliberately upfront that this is NOT the official path:
 * the password only ever leaves the device once, to Garmin's own sign-in endpoint, and
 * nothing else - but this protocol is unsupported by Garmin and can break without notice
 * if they change it, unlike the Health Connect integration above.
 */
@Composable
private fun GarminSection(app: FitnessSummaryApp) {
    val scope = rememberCoroutineScope()
    var uiState by remember {
        mutableStateOf(if (app.garminAuth.isLoggedIn) GarminUiState.LOGGED_IN else GarminUiState.LOGGED_OUT)
    }
    var email by remember { mutableStateOf(app.garminAuth.savedEmail.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var mfaCode by remember { mutableStateOf("") }
    var mfaMethod by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    val syncState by app.garminSync.state.collectAsState()

    InfoCard(title = "Garmin напрямую (неофициально)") {
        Chip(if(app.garminAuth.isLoggedIn) "Аккаунт подключён" else "Требуется вход",
            if(app.garminAuth.isLoggedIn) positiveTextColor() else MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Прямое получение фирменных показателей Garmin. Интеграция неофициальная.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        ExpandableSection("Что получает Garmin напрямую","Данные, ограничения и вход") {
            Text("Оценка сна, ВСР, готовность, VO2max, стресс, Body Battery, интенсивные минуты, вес и показатели тренировок. Протокол может измениться без предупреждения. Пароль используется при входе; далее используется токен.")
        }

        errorText?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp)
            )
        }

        when (uiState) {
            GarminUiState.LOGGED_OUT -> {
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Email Garmin") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Пароль") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                )
                Button(
                    onClick = {
                        errorText = null
                        busy = true
                        scope.launch {
                            when (val result = app.garminAuth.login(email.trim(), password)) {
                                is GarminLoginResult.Success -> {
                                    password = ""
                                    uiState = GarminUiState.LOGGED_IN
                                }
                                is GarminLoginResult.MfaRequired -> {
                                    mfaMethod = result.method
                                    uiState = GarminUiState.ENTERING_MFA
                                }
                                is GarminLoginResult.Failed -> {
                                    errorText = "Не удалось войти: ${result.reason}"
                                }
                            }
                            busy = false
                        }
                    },
                    enabled = !busy && email.isNotBlank() && password.isNotBlank(),
                    modifier = Modifier.padding(top = 10.dp)
                ) {
                    Text(if (busy) "Вхожу..." else "Войти в Garmin")
                }
            }

            GarminUiState.ENTERING_MFA -> {
                Text(
                    text = "Garmin прислал код подтверждения ($mfaMethod) - введите его:",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 10.dp)
                )
                OutlinedTextField(
                    value = mfaCode,
                    onValueChange = { mfaCode = it },
                    label = { Text("Код") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                )
                Button(
                    onClick = {
                        errorText = null
                        busy = true
                        scope.launch {
                            when (val result = app.garminAuth.submitMfaCode(mfaCode.trim())) {
                                is GarminLoginResult.Success -> {
                                    mfaCode = ""
                                    uiState = GarminUiState.LOGGED_IN
                                }
                                is GarminLoginResult.Failed -> {
                                    errorText = "Код не подошёл: ${result.reason}"
                                }
                                is GarminLoginResult.MfaRequired -> {
                                    errorText = "Запросите код ещё раз"
                                }
                            }
                            busy = false
                        }
                    },
                    enabled = !busy && mfaCode.isNotBlank(),
                    modifier = Modifier.padding(top = 10.dp)
                ) {
                    Text(if (busy) "Проверяю..." else "Подтвердить")
                }
            }

            GarminUiState.LOGGED_IN -> {
                StatRow("Вошли как", app.garminAuth.savedEmail ?: "Garmin")

                when (val state = syncState) {
                    is GarminSyncManager.State.Running -> {
                        Text(
                            text = if (state.total > 0) {
                                "Читаю день ${state.done + 1} из ${state.total}..."
                            } else {
                                "Читаю историю, дней пройдено: ${state.done}..."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                    is GarminSyncManager.State.Success -> {
                        Text(
                            text = buildString {
                                append("Обновлено дней: ${state.daysWritten}")
                                if (state.daysSkipped > 0) append(", пропущено уже загруженных: ${state.daysSkipped}")
                                append(" (${formatTime(state.atMillis)})")
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = metricPalette().distance,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                        // Which sections came back empty, and whether that was Garmin
                        // saying "nothing here" or a call that failed. Without this the
                        // only symptom of a dead endpoint is a screen that quietly lacks
                        // a card, which is indistinguishable from "you slept badly".
                        state.historyNote?.let { note ->
                            Text(
                                text = note,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        val quiet = state.sections.filter { it.stored == 0 && (it.noData > 0 || it.failed > 0) }
                        quiet.forEach { section ->
                            Text(
                                text = if (section.hasProblem) {
                                    "${section.label} — не удалось прочитать (${section.failed})"
                                } else {
                                    "${section.label} — Garmin не отдаёт эти данные для вашего аккаунта"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (section.hasProblem) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }
                    is GarminSyncManager.State.Failed -> {
                        Text(
                            text = state.reason,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                    GarminSyncManager.State.Idle -> Unit
                }

                val running = syncState is GarminSyncManager.State.Running
                Row(
                    modifier = Modifier.padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { app.launchPersistent { app.garminSync.syncRecent() } },
                        enabled = !running
                    ) {
                        Text("Синхронизировать")
                    }
                    OutlinedButton(
                        onClick = { app.launchPersistent { app.garminSync.syncAllHistory() } },
                        enabled = !running
                    ) {
                        Text("Вся история")
                    }
                }
                // Recomputed whenever the sync state changes, so the depth reached updates
                // as soon as a run ends. This is the answer to "did pressing it again do
                // anything" - previously the only evidence was a counter that restarted
                // from zero every time, which said the opposite of the truth.
                val historyFrontier = remember(syncState) { app.garminSync.historyProgress() }
                historyFrontier.oldestCovered?.let { oldest ->
                    Text(
                        text = if (historyFrontier.complete) {
                            "История пройдена до конца (глубже $oldest у Garmin данных нет)."
                        } else {
                            "История загружена до $oldest — следующее нажатие «Вся история» продолжит отсюда, а не с сегодняшнего дня."
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = metricPalette().distance,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                Text(
                    text = "«Вся история» идёт назад по 30 дней и останавливается там, где у Garmin " +
                        "кончаются данные — глубина не ограничена, дата начала аккаунта определяется " +
                        "сама. Пройденная глубина запоминается: прерванная загрузка продолжается " +
                        "с того же места, а не начинается заново — можно просто нажать ещё раз. " +
                        "Последние дни перечитываются всегда — Garmin дописывает их задним числом.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
                TextButton(
                    onClick = { app.launchPersistent { app.garminSync.forgetSyncMarks() } },
                    enabled = !running
                ) {
                    Text("Забыть отметки и перечитать всё")
                }
                TextButton(
                    onClick = {
                        app.garminAuth.logout()
                        uiState = GarminUiState.LOGGED_OUT
                        email = ""
                    }
                ) {
                    Text("Выйти")
                }
            }
        }
    }
}

/**
 * Surfaces AppLog (see debug/AppLog.kt) directly on the Я tab. Exists specifically so
 * "Garmin data doesn't come through" stops being a screenshot-and-guess conversation:
 * several read/write paths deliberately swallow exceptions rather than crash (a denied
 * Health Connect permission, a Firestore write rejected by the rules), and this is
 * where those now actually get recorded. "Поделиться логами" hands over the whole file.
 */
// FlowRow is still marked experimental in Compose Foundation, same as on «Тренды».
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LogsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshKey by remember { mutableIntStateOf(0) }
    val entries = remember(refreshKey) { AppLog.recentEntries().take(20) }

    InfoCard(title = "Логи") {
        Text(
            text = "Что реально произошло при последней синхронизации Health Connect и " +
                "Firestore. Если какие-то данные Garmin не приходят - нажми «Сохранить в " +
                "Загрузки» и пришли файл оттуда, по нему видна точная причина, а не только симптом.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (entries.isEmpty()) {
            Text(
                text = "Пока пусто - выполните синхронизацию, чтобы здесь что-то появилось.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp)
            )
        } else {
            Column(modifier = Modifier.padding(top = 8.dp)) {
                entries.forEach { entry -> LogEntryLine(entry) }
            }
        }

        // «Поделиться логами» alone eats half the width, so all three do not fit one
        // line on a phone - and a plain Row pushes the last one past the right edge
        // instead of wrapping, exactly as the sync buttons above did.
        FlowRow(
            modifier = Modifier.padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(onClick = { refreshKey++ }) {
                Text("Обновить")
            }
            Button(
                onClick = {
                    val file = AppLog.logFileOrNull()
                    if (file == null) {
                        Toast.makeText(context, "Логов пока нет", Toast.LENGTH_SHORT).show()
                    } else {
                        scope.launch {
                            Toast.makeText(
                                context,
                                DownloadsWriter.save(
                                    context,
                                    file,
                                    AppLog.downloadFileName(),
                                    AppLog.MIME_TYPE
                                ).message,
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            ) {
                Text("Сохранить в Загрузки")
            }
            ConfirmAction("Очистить логи","Очистить журнал диагностики?",
                "Записи диагностики будут удалены. Тренировки и измерения останутся.","Очистить") {
                AppLog.clear();refreshKey++
            }
        }
    }
}

@Composable
private fun LogEntryLine(entry: AppLog.Entry) {
    val palette = metricPalette()
    val color = when (entry.level) {
        AppLog.Level.ERROR -> MaterialTheme.colorScheme.error
        AppLog.Level.WARN -> warningTextColor()
        AppLog.Level.INFO -> MaterialTheme.colorScheme.onSurface
        AppLog.Level.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = "${formatTime(entry.timestampMillis)}  [${entry.tag}] ${entry.message}" +
            (entry.detail?.let { " — $it" } ?: ""),
        style = MaterialTheme.typography.labelMedium,
        color = color,
        maxLines = 2,
        modifier = Modifier.padding(vertical = 2.dp)
    )
}

@Composable
private fun AccountSection(app: FitnessSummaryApp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    InfoCard(title = "Аккаунт и облако") {
        if (!FirebaseSetup.isConfigured) {
            Text(
                text = "Облако недоступно в этой версии. Данные на устройстве остаются доступны офлайн.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return@InfoCard
        }

        val user by app.authManager.authStateFlow()
            .collectAsState(initial = app.authManager.currentUser)

        if (user == null) {
            Text(
                text = "Войдите, чтобы данные синхронизировались между устройствами.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = {
                    scope.launch {
                        val result = app.authManager.signInWithGoogle(context)
                        if (result.isFailure) {
                            Toast.makeText(
                                context,
                                "Не удалось войти: ${result.exceptionOrNull()?.message}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                },
                modifier = Modifier.padding(top = 8.dp)
            ) {
                Text("Войти через Google")
            }
        } else {
            StatRow("Вы вошли как", user?.email ?: user?.uid.orEmpty())
            TextButton(onClick = { app.authManager.signOut() }) {
                Text("Выйти")
            }
        }
    }
}

@Composable
private fun ExportSection(app: FitnessSummaryApp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf(false) }

    InfoCard(title = "Экспорт данных") {
        Text(
            text = "Выгружает все дни, тренировки и все данные Garmin (сон, ВСР, готовность, " +
                "статус тренировок, вес, стресс) в один JSON — удобно для анализа. " +
                "Файл кладётся в папку «Загрузки», откуда его видит любой файловый менеджер.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(
            onClick = {
                exporting = true
                scope.launch {
                    try {
                        val file = withContext(Dispatchers.IO) {
                            DataExporter.export(context, app.summaryRepository, app.workoutRepository, app.database)
                        }
                        val saved = DownloadsWriter.save(context, file, file.name, DataExporter.MIME_TYPE)
                        Toast.makeText(context, saved.message, Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        Toast.makeText(
                            context,
                            "Не удалось выгрузить: ${e.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    } finally {
                        exporting = false
                    }
                }
            },
            enabled = !exporting,
            modifier = Modifier.padding(top = 8.dp)
        ) {
            Text(if (exporting) "Готовлю..." else "Сохранить JSON в Загрузки")
        }
    }
}

@Composable
private fun UpdateSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<UpdateCheckResult?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var downloadNote by remember { mutableStateOf<String?>(null) }
    fun openInBrowser(url: String) {
        try {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        } catch (_: Exception) {
            downloadNote = "Не удалось открыть браузер. Откройте страницу релиза вручную."
        }
    }

    InfoCard(title = "Обновления") {
        StatRow("Текущая версия", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")

        when (val current = result) {
            is UpdateCheckResult.UpToDate -> Text(
                text = "Установлена последняя версия.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )

            is UpdateCheckResult.Failed -> Text(
                text = current.reason,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 6.dp)
            )

            is UpdateCheckResult.UpdateAvailable -> {
                Text(
                    text = "Доступна версия ${current.release.versionCode} — ${current.release.releaseName}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 6.dp)
                )
                if (current.release.canInstallDirectly) {
                    Button(
                        onClick = {
                            downloadNote = null
                            if (!ApkInstaller.canRequestInstalls(context)) {
                                downloadNote = "Разрешите установку из этого приложения, вернитесь и нажмите кнопку ещё раз."
                                try {
                                    ApkInstaller.requestInstallPermission(context)
                                } catch (_: Exception) {
                                    downloadNote = "Не удалось открыть разрешение установки. Скачайте APK через браузер."
                                }
                                return@Button
                            }
                            downloading = true
                            scope.launch {
                                try {
                                    when (val download = withContext(Dispatchers.IO) {
                                        ApkInstaller.download(context, current.release.downloadUrl, current.release.versionCode)
                                    }) {
                                        is ApkInstaller.DownloadResult.Ready -> {
                                            try {
                                                ApkInstaller.install(context, download.file)
                                            } catch (_: Exception) {
                                                downloadNote = "APK скачан, но не удалось открыть системную установку."
                                            }
                                        }
                                        is ApkInstaller.DownloadResult.Failed -> downloadNote = download.reason
                                    }
                                } finally {
                                    downloading = false
                                }
                            }
                        },
                        enabled = !downloading,
                        modifier = Modifier.padding(top = 8.dp)
                    ) {
                        Text(if (downloading) "Скачиваю..." else "Скачать и установить")
                    }
                    OutlinedButton(
                        onClick = { openInBrowser(current.release.downloadUrl) },
                        enabled = !downloading,
                        modifier = Modifier.padding(top = 4.dp)
                    ) { Text("Скачать APK через браузер") }
                }
                OutlinedButton(
                    onClick = { openInBrowser(current.release.pageUrl) },
                    enabled = !downloading,
                    modifier = Modifier.padding(top = 4.dp)
                ) { Text("Открыть страницу релиза") }
            }

            null -> Unit
        }

        if (result is UpdateCheckResult.Failed) {
            OutlinedButton(onClick = { openInBrowser("https://github.com/vvp310792/Fitness_app/releases/latest") }) {
                Text("Открыть последние релизы в браузере")
            }
        }
        downloadNote?.let { message ->
            Text(message, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp))
        }

        Row(modifier = Modifier.padding(top = 8.dp)) {
            OutlinedButton(
                onClick = {
                    checking = true
                    downloadNote = null
                    scope.launch {
                        result = withContext(Dispatchers.IO) {
                            UpdateChecker.check(BuildConfig.VERSION_CODE)
                        }
                        checking = false
                    }
                },
                enabled = !checking && !downloading
            ) {
                if (checking) {
                    CircularProgressIndicator(modifier = Modifier.padding(end = 8.dp))
                }
                Text("Проверить обновления")
            }
        }
    }
}

@Composable
private fun AboutSection() {
    InfoCard(title = "О приложении") {
        Column {
            Text(
                text = "Приложение объединяет локальные данные Health Connect, Garmin, Strava, GymUp, Google Fit и проверенную копию с ПК. " +
                    "При совпадении исходные записи сохраняются, а тренировка учитывается один раз.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Оценка сна, Body Battery, стресс, готовность и нагрузка доступны при наличии соответствующих данных Garmin. " +
                    "Прямое подключение Garmin неофициальное. Без сети используется последняя доступная локальная копия.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
    }
}

/**
 * Import of the gym log the user keeps in a separate workout app. Its own card rather
 * than a corner of the scale one: different data, different file, different question -
 * and the only place in the app where the numbers come from a text file the user exports
 * by hand, which is worth stating plainly rather than hiding behind a generic "импорт".
 */
/**
 * The user's maximum heart rate - the single number every zone boundary on «Тренды» is a
 * percentage of.
 *
 * It lives here rather than on the chart because it is a setting, like every other
 * configuration in this app, and because the two things it needs saying about it are
 * long: what the estimate is worth, and why the app will not just adopt it silently.
 *
 * The estimate offered alongside is the 95th percentile of the user's own recorded
 * session maxima over the last year. That is a **floor**, not an estimate of the true
 * maximum: it can only see efforts that were actually made, so a deliberately easy season
 * reads 20-30 bpm low and would shift every band down with it, turning easy training into
 * apparent threshold work. Which is exactly why it is shown as a suggestion with a button,
 * never written in on the user's behalf.
 */
// FlowRow is still marked experimental in Compose Foundation, same as on «Тренды».
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeartRateZoneSection(app: FitnessSummaryApp) {
    val today = remember { java.time.LocalDate.now() }
    val sampleFrom = remember { today.minusDays((IntensityAnalytics.HR_MAX_SAMPLE_DAYS - 1).toLong()) }
    val palette = metricPalette()

    val storedHrMax by app.heartRateZones.hrMax.collectAsState()
    val garminZones by remember { app.database.garminHeartRateZoneDao().observeAll() }
        .collectAsState(initial = emptyList())
    val archive: com.fitnessapp.summary.analytics.ArchiveResult? by remember(app) { app.unifiedRead.observeArchive() }.collectAsState(initial=null)
    val sample=remember(archive,sampleFrom,today) { com.fitnessapp.summary.analytics.WorkoutPeriod.between(archive,sampleFrom.toEpochDay(),today.toEpochDay()) }
    val suggested=remember(sample) { IntensityAnalytics.suggestHrMax(sample.intensitySessions()) }
    val fromGarmin = remember(garminZones) { IntensityAnalytics.garminDefault(garminZones) }
    val inForce = remember(garminZones, storedHrMax, suggested) {
        ZoneLadders.of(garminZones, storedHrMax, suggested)?.primary
    }

    var input by remember(storedHrMax) { mutableStateOf(if (storedHrMax > 0) storedHrMax.toString() else "") }
    var error by remember { mutableStateOf<String?>(null) }
    var showRaw by remember { mutableStateOf(false) }

    InfoCard(title = "Пульсовые зоны") {
        Text(
            text = "Зоны читаются прямо из ваших настроек Garmin — там уже задан и " +
                "максимальный пульс, и границы, и способ их расчёта. Приложение их не " +
                "моделирует: это тот же принцип, что и везде здесь — Garmin первоисточник. " +
                "Обновляются одним запросом при каждой синхронизации.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // What Garmin actually returned - the point of the whole card. Shown verbatim
        // rather than folded into the numbers, because the field names in this payload
        // were the one thing that couldn't be verified against a reference implementation.
        if (fromGarmin != null) {
            // Every profile, not just DEFAULT. Garmin counts a run on the running ladder
            // and the gym on the default one, so showing only one of them would contradict
            // the minutes on «Тренды» - which come from Garmin's own per-sport count.
            val ladders = ZoneLadders.of(garminZones, manualHrMax = 0, estimatedHrMax = null)?.all.orEmpty()
            StatRow("Источник зон", "Garmin · профилей ${ladders.size}")
            if (fromGarmin.maxHeartRate > 0) StatRow("Максимальный пульс", "${fromGarmin.maxHeartRate} уд/мин")
            ladders.forEach { ladder ->
                Text(
                    text = "${zoneProfileName(ladder.sport)} · ${zoneMethodName(ladder.method)}",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 10.dp)
                )
                HeartRateZone.entries.forEach { zone ->
                    val lower = ladder.lowerBpm(zone)
                    val upper = ladder.upperBpmExclusive(zone)
                    StatRow(
                        "Z${zone.number} · ${zone.title}",
                        if (upper != null) "$lower\u2013${upper - 1} уд/мин" else "$lower и выше"
                    )
                }
            }
            if (garminZones.size > 1) {
                Text(
                    text = "Профилей больше одного, и считаются они по-разному — поэтому один и тот же " +
                        "пульс может попадать в разные зоны в зависимости от вида спорта. Минуты на " +
                        "«Трендах» Garmin считает по этим самым профилям, так что противоречия нет: " +
                        "там, где лестниц несколько, диапазоны в уд/мин не печатаются рядом с зоной, " +
                        "а смотрятся здесь.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        } else if (garminZones.isNotEmpty()) {
            // Garmin answered but the floors didn't come out as five ascending numbers.
            // This is the case the raw response exists for - it says whether Garmin sent
            // nothing or sent it under names the parser didn't recognise.
            Text(
                text = "Garmin ответил, но разобрать зоны не удалось — границы пришли не в том " +
                    "виде, которого ждёт разбор. Это единственный ответ Garmin в приложении, " +
                    "чьи имена полей не удалось сверить с эталонной реализацией, поэтому " +
                    "ответ сохранён целиком. Покажите его — по нему разбор чинится за минуту.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 6.dp)
            )
            TextButton(onClick = { showRaw = !showRaw }) {
                Text(if (showRaw) "Скрыть ответ Garmin" else "Показать ответ Garmin")
            }
            if (showRaw) {
                Text(
                    text = garminZones.joinToString("\n\n") { it.rawJson },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Text(
                text = if (app.garminAuth.isLoggedIn) {
                    "Зоны из Garmin ещё не загружены. Нажмите «Синхронизировать» в секции " +
                        "«Garmin напрямую» выше — это один запрос."
                } else {
                    "Войдите в Garmin в секции выше, и зоны подтянутся сами. Без входа " +
                        "остаётся ручной ввод максимального пульса — границы посчитаются от него " +
                        "по формуле Garmin (60/70/80/90 %)."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        // The manual override sits under Garmin's own numbers, not above them in the
        // reading order: it is the exception now, not the mechanism.
        Text(
            text = "Задать максимальный пульс вручную (перекрывает зоны Garmin):",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 10.dp)
        )
        OutlinedTextField(
            value = input,
            onValueChange = {
                input = it.filter { ch -> ch.isDigit() }.take(3)
                error = null
            },
            label = { Text("Максимальный пульс, уд/мин") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            isError = error != null,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
        )
        error?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error
            )
        }

        // «Вернуться к зонам Garmin» next to «Сохранить» does not fit one phone line, and
        // that is the button this whole section exists to keep reachable - a plain Row
        // would push it off the right edge in exactly the state where it matters.
        FlowRow(
            modifier = Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val value = input.toIntOrNull()
                    // Rejected, not clamped: a typo of 19 or 900 is not a heart rate
                    // anybody meant, and quietly turning it into 120 or 230 would hide the
                    // typo behind bands that look perfectly plausible.
                    error = if (value != null && app.heartRateZones.set(value)) {
                        null
                    } else {
                        "Введите число от ${HeartRateZoneStore.ALLOWED.first} до ${HeartRateZoneStore.ALLOWED.last}."
                    }
                },
                enabled = input.isNotBlank() && input.toIntOrNull() != storedHrMax
            ) {
                Text("Сохранить")
            }
            if (storedHrMax > 0) {
                ConfirmAction(if(fromGarmin!=null)"Вернуться к зонам Garmin" else "Сбросить максимум",
                    "Сбросить ручное значение?","Пульсовые зоны будут снова рассчитаны по доступным данным Garmin или оценке. История тренировок не изменится.","Сбросить") {
                    app.heartRateZones.clear();input="";error=null
                }
            } else if (suggested != null && fromGarmin == null) {
                OutlinedButton(onClick = {
                    input = suggested.toString()
                    error = null
                }) {
                    Text("Подставить $suggested")
                }
            }
        }

        // A manual value quietly shadowing real Garmin zones is exactly the failure this
        // whole change was made to stop, so it is never silent.
        if (storedHrMax > 0 && fromGarmin != null) {
            Text(
                text = "Сейчас используется ваш ручной максимум $storedHrMax, а не зоны Garmin. " +
                    "Кнопка выше вернёт гарминовские.",
                style = MaterialTheme.typography.labelMedium,
                color = warningTextColor(),
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        if (inForce?.source == ZoneSource.ESTIMATED && suggested != null) {
            Text(
                text = "Пока зон нет ни из Garmin, ни вручную, границы считаются от оценки " +
                    "$suggested уд/мин — это 95-й процентиль ваших максимумов за " +
                    "${formatDays(IntensityAnalytics.HR_MAX_SAMPLE_DAYS)}. Оценка занижает: видны " +
                    "только те усилия, которые действительно были.",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        if (storedHrMax > 0 && suggested != null && storedHrMax < suggested) {
            Text(
                text = "Заданный максимум ниже, чем 95-й процентиль ваших записей ($suggested). " +
                    "Значит часть тренировок проходила выше «максимума» — стоит перепроверить число.",
                style = MaterialTheme.typography.labelMedium,
                color = warningTextColor(),
                modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}

/**
 * The Strava bulk export - the only source in this app that reaches back before the watch.
 *
 * Says the overlap out loud instead of promising it away: on this account 1236 of 3028 rows
 * are sessions Garmin already has, they are stored anyway, and the charts drop them on read.
 * A number the user can check is worth more than a reassurance, and the count shrinks by
 * itself as Garmin backfills - which is exactly why it is not decided at import time.
 */
@Composable
private fun StravaSection(app: FitnessSummaryApp) {
    val importState by app.stravaImport.state.collectAsState()
    val count by remember { app.database.stravaActivityDao().observeCount() }.collectAsState(initial = 0)
    var period by remember { mutableStateOf<String?>(null) }
    var showHelp by remember { mutableStateOf(false) }
    val palette = metricPalette()

    LaunchedEffect(count) {
        val dao = app.database.stravaActivityDao()
        val first = dao.firstDay()
        val last = dao.lastDay()
        period = if (first != null && last != null) {
            "${formatDayMonth(java.time.LocalDate.ofEpochDay(first))} ${java.time.LocalDate.ofEpochDay(first).year} — " +
                "${formatDayMonth(java.time.LocalDate.ofEpochDay(last))} ${java.time.LocalDate.ofEpochDay(last).year}"
        } else {
            null
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) app.launchPersistent { app.stravaImport.importFrom(uri) }
    }

    InfoCard(title = "История из Strava") {
        Text("Импорт файла activities.csv. Сохранённые занятия сверяются с единым архивом.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        ExpandableSection("Правила сверки Strava","Как предотвращается повторный учёт") {
            Text("Исходные строки сохраняются. Подтверждённые копии Garmin объединяются, исторические занятия Strava и записи без подтверждённого совпадения остаются доступны. Неоднозначные группы показываются для сверки отдельно.")
        }

        if (count > 0) {
            StatRow("Тренировок загружено", count.toString())
            period?.let { StatRow("Период", it) }
        }

        when (val state = importState) {
            StravaImportManager.State.Running -> Text(
                text = "Читаю файл...",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )

            is StravaImportManager.State.Success -> {
                val result = state.result
                val from = java.time.LocalDate.ofEpochDay(result.firstEpochDay)
                val to = java.time.LocalDate.ofEpochDay(result.lastEpochDay)
                Column(modifier = Modifier.padding(top = 6.dp)) {
                    Text(
                        text = "Загружено ${result.imported} тренировок, " +
                            "${formatDayMonth(from)} ${from.year} — ${formatDayMonth(to)} ${to.year} " +
                            "(${formatTime(state.atMillis)}).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = positiveTextColor()
                    )
                    Text(
                        text = "Новых при импорте: ${result.fresh}. Предварительных совпадений: ${result.duplicates}. Итоговый учёт — после сверки архива.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    val distances = app.stravaImport.distanceSummary(result.sports)
                    if (distances.isNotEmpty()) {
                        Text(
                            text = "В объём по неделям: $distances.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    // Named rather than swallowed, same as the gym log's unidentified
                    // exercises: a sport that matched no bucket looks exactly like a sport
                    // that never synced, and that ambiguity has cost this app months of
                    // missing rides once already.
                    val other = result.sports.filterKeys { DistanceSport.ofStrava(it) == null }
                    if (other.isNotEmpty()) {
                        Text(
                            text = "Без дистанции в объёме: " +
                                other.entries.sortedByDescending { it.value }
                                    .joinToString(", ") { "${it.key.lowercase()} ${it.value}" } +
                                ". Они сохранены и участвуют в пульсовых зонах.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    if (result.skippedRows > 0) {
                        Text(
                            text = "Пропущено строк: ${result.skippedRows} — без разбираемой даты " +
                                "или с датой вне разумного диапазона (в выгрузке такие есть).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
            }

            is StravaImportManager.State.Failed -> Text(
                text = state.reason,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 6.dp)
            )

            StravaImportManager.State.Idle -> Unit
        }

        Button(
            onClick = { importLauncher.launch(arrayOf("*/*")) },
            enabled = importState !is StravaImportManager.State.Running,
            modifier = Modifier.padding(top = 8.dp)
        ) {
            Text(if (count > 0) "Обновить из файла" else "Выбрать activities.csv")
        }

        TextButton(onClick = { showHelp = !showHelp }) {
            Text(if (showHelp) "Скрыть подробности" else "Где взять файл")
        }
        if (showHelp) {
            Text(
                text = "Strava → Настройки → Мой аккаунт → «Загрузить или удалить аккаунт» → " +
                    "«Запросить архив». На почту придёт .zip; внутри нужен один файл — " +
                    "activities.csv. Остальное (логины, контакты, сообщения, платежи) " +
                    "приложению не нужно и не читается.\n\n" +
                    "Если в выгрузке нет пульса, объём занятий может быть доступен, а интенсивность — нет. Дневные показатели из этого файла не импортируются.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        if (count > 0) {
            ConfirmAction("Удалить импорт Strava","Удалить историю Strava?",
                "Будут удалены импортированные записи Strava ($count). Для восстановления может понадобиться повторный импорт файла.") {
                app.launchPersistent { app.stravaImport.forget() }
            }
        }
    }
}

/**
 * Google Takeout - the days before the watch, for everything that is not a workout.
 *
 * Strava's export brought the sessions back to 2015; this brings what happened between them:
 * steps, calories, heart rate, resting heart rate and weight from the phone and the Mi Band.
 * Health Connect cannot answer for those years - walking its whole history on this account
 * found 38 days with a real measurement, not 4000 - and Garmin has no day before December 2021.
 *
 * The archive is read straight out of the `.zip`, streamed: 68 MB on disk holds 1264 MB of
 * JSON, and only Google's own cross-device merged streams are parsed. Summing the per-device
 * files instead would count the same steps once per phone that recorded them.
 */
@Composable
private fun GoogleFitSection(app: FitnessSummaryApp) {
    val importState by app.fitImport.state.collectAsState()
    val count by remember { app.database.fitDayDao().observeCount() }.collectAsState(initial = 0)
    var period by remember { mutableStateOf<String?>(null) }
    var showHelp by remember { mutableStateOf(false) }
    val palette = metricPalette()

    LaunchedEffect(count) {
        val dao = app.database.fitDayDao()
        val first = dao.firstDay()
        val last = dao.lastDay()
        period = if (first != null && last != null) {
            "${formatDayMonth(java.time.LocalDate.ofEpochDay(first))} ${java.time.LocalDate.ofEpochDay(first).year} — " +
                "${formatDayMonth(java.time.LocalDate.ofEpochDay(last))} ${java.time.LocalDate.ofEpochDay(last).year}"
        } else {
            null
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) app.launchPersistent { app.fitImport.importFrom(uri) }
    }

    InfoCard(title = "История из Google Fit") {
        Text("Архив Google Takeout: исторические дневные показатели.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        ExpandableSection("Правила импорта Google Fit","Приоритет источников") {
            Text("Читаются объединённые Google потоки, а не сумма отдельных устройств. Google Fit заполняет отсутствующие поля, не заменяя доступные измерения более приоритетных источников.")
        }

        if (count > 0) {
            StatRow("Дней загружено", count.toString())
            period?.let { StatRow("Период", it) }
        }

        when (val state = importState) {
            is FitImportManager.State.Running -> Text(
                text = state.note,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )

            is FitImportManager.State.Success -> {
                val result = state.result
                val from = java.time.LocalDate.ofEpochDay(result.firstEpochDay)
                val to = java.time.LocalDate.ofEpochDay(result.lastEpochDay)
                Column(modifier = Modifier.padding(top = 6.dp)) {
                    Text(
                        text = "Загружено ${result.days} дней, " +
                            "${formatDayMonth(from)} ${from.year} — ${formatDayMonth(to)} ${to.year} " +
                            "(${formatTime(state.atMillis)}).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = warningTextColor()
                    )
                    Text(
                        text = FitImportManager.freshLine(result) + " — они не перекроют числа Garmin.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    val what = FitImportManager.summary(result)
                    if (what.isNotEmpty()) {
                        Text(
                            text = "Дней с данными: $what.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    // Named rather than swallowed - the same rule as unidentified gym
                    // exercises and unmatched Strava sports. A merged stream this parser
                    // does not know looks exactly like a metric the archive never had.
                    if (result.unknownStreams.isNotEmpty()) {
                        Text(
                            text = "Неузнанные объединённые потоки: " +
                                result.unknownStreams.joinToString(", ") { it.substringAfterLast(':') } +
                                ". Они не прочитаны — пришлите лог, если чего-то не хватает.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    if (result.csvDays > 0) {
                        Text(
                            text = "Из сводной таблицы Google: ${result.csvDays} дней" +
                                if (result.csvSkippedRows > 0) ", пропущено строк ${result.csvSkippedRows} (без измерений)." else ".",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    if (result.csvMissingColumns.isNotEmpty()) {
                        Text(
                            text = "В таблице не нашлись колонки: ${result.csvMissingColumns.joinToString(", ")}. " +
                                "Возможно, у выгрузки другой язык — пришлите лог.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    if (result.sleepFilesSeen > 0) {
                        Text(
                            text = "Ночей: ${result.nights} из ${result.sleepFilesSeen} файлов сна — " +
                                "короче часа не считается ночью.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    if (result.fabricatedRemoved > 0) {
                        Text(
                            text = "Убрано дней без единого измерения: ${result.fabricatedRemoved} — " +
                                "в них были только калории, посчитанные Google из профиля.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    Text(
                        text = "Потоков и таблиц прочитано: ${result.filesRead}, файлов пропущено: ${result.filesSkipped}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }

            is FitImportManager.State.Failed -> Text(
                text = state.reason,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 6.dp)
            )

            FitImportManager.State.Idle -> Unit
        }

        Button(
            onClick = { importLauncher.launch(arrayOf("*/*")) },
            enabled = importState !is FitImportManager.State.Running,
            modifier = Modifier.padding(top = 8.dp)
        ) {
            Text(if (count > 0) "Добавить ещё часть архива" else "Выбрать архив Takeout (.zip)")
        }

        TextButton(onClick = { showHelp = !showHelp }) {
            Text(if (showHelp) "Скрыть подробности" else "Где взять архив")
        }
        if (showHelp) {
            Text(
                text = "takeout.google.com → снять все галочки → отметить Fit → «Следующий шаг» → " +
                    "«Создать экспорт». На почту придёт ссылка; архив приезжает **несколькими " +
                    "частями, и нужны все** — они несут разное: в одной лежат объединённые потоки " +
                    "(из них пульс покоя), в другой — сводная таблица по дням и сеансы сна. " +
                    "Выбирайте их по очереди, импорт складывает части и ничего не затирает.\n\n" +
                    "Файл большой, разбор занимает минуту-другую: внутри 68 МБ лежит больше " +
                    "гигабайта JSON. Тренировки из архива (.tcx) намеренно не читаются — это те " +
                    "же сессии, что уже пришли из Strava и Garmin.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        if (count > 0) {
            ConfirmAction("Удалить импорт Google Fit","Удалить историю Google Fit?",
                "Будут удалены импортированные дневные данные Google Fit ($count дней). Для восстановления может понадобиться исходный архив.") {
                app.launchPersistent { app.fitImport.forget() }
            }
        }
    }
}

@Composable
private fun StrengthSection(app: FitnessSummaryApp) {
    val importState by app.strengthImport.state.collectAsState()
    val sessionCount by remember { app.database.strengthSetDao().observeSessionCount() }.collectAsState(initial = 0)
    var period by remember { mutableStateOf<String?>(null) }
    var showHelp by remember { mutableStateOf(false) }
    val palette = metricPalette()

    LaunchedEffect(sessionCount) {
        val dao = app.database.strengthSetDao()
        val first = dao.firstDay()
        val last = dao.lastDay()
        period = if (first != null && last != null) {
            "${formatDayMonth(java.time.LocalDate.ofEpochDay(first))} ${java.time.LocalDate.ofEpochDay(first).year} — " +
                "${formatDayMonth(java.time.LocalDate.ofEpochDay(last))} ${java.time.LocalDate.ofEpochDay(last).year}"
        } else {
            null
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) app.launchPersistent { app.strengthImport.importFrom(uri) }
    }

    InfoCard(title = "Силовые тренировки") {
        Text("Резервная копия GymUp (.db) или текстовая выгрузка подходов.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        ExpandableSection("Правила повторного импорта GymUp","Что заменяется при обновлении файла") {
            Text("Повторный импорт распознаёт подход по тренировке, упражнению и номеру. Бэкап заменяет охваченный период, поэтому исправления журнала могут обновить сохранённые данные. Автоматическое создание бэкапа зависит от настроек GymUp.")
        }

        if (sessionCount > 0) {
            StatRow("Тренировок загружено", sessionCount.toString())
            period?.let { StatRow("Период", it) }
        }

        when (val state = importState) {
            is StrengthImportManager.State.Running -> Text(
                text = state.step,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
            is StrengthImportManager.State.Success -> Column(modifier = Modifier.padding(top = 6.dp)) {
                val source = if (state.fromBackup) "Из бэкапа базы" else "Из текстовой выгрузки"
                val range = if (state.firstEpochDay > 0) {
                    val from = java.time.LocalDate.ofEpochDay(state.firstEpochDay)
                    val to = java.time.LocalDate.ofEpochDay(state.lastEpochDay)
                    ", период ${formatDayMonth(from)} ${from.year} — ${formatDayMonth(to)} ${to.year}"
                } else {
                    ""
                }
                Text(
                    text = "$source: тренировок ${state.sessions}, подходов ${state.sets}" +
                        (if (state.skippedLines > 0) ", пропущено строк ${state.skippedLines}" else "") +
                        "$range (${formatTime(state.atMillis)}).\n${state.liftSummary}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = positiveTextColor()
                )
                // Named, not swallowed. The sets are in the totals either way; what is missing
                // is only the name, and saying so is the difference between "this exercise was
                // not recorded" and "this app cannot name what was recorded".
                if (state.unidentified.isNotEmpty()) {
                    Text(
                        text = "Упражнений без названия: ${state.unidentified.size}. Их подходы " +
                            "загружены и посчитаны, но названия в бэкапе нет — зальное приложение " +
                            "хранит их у себя, а не в файле. В базовые упражнения они не попадут, " +
                            "пока не получат имя.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    state.unidentified.forEach { unknown ->
                        val from = java.time.LocalDate.ofEpochDay(unknown.firstEpochDay)
                        val to = java.time.LocalDate.ofEpochDay(unknown.lastEpochDay)
                        Text(
                            text = "• №${unknown.exerciseId}: подходов ${unknown.sets} " +
                                "в ${unknown.sessions} тренировках, ${from.year}—${to.year}, " +
                                "макс ${formatDecimal(unknown.maxWeightKg)} кг",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
            }
            is StrengthImportManager.State.Failed -> Text(
                text = state.reason,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 6.dp)
            )
            StrengthImportManager.State.Idle -> Unit
        }

        Button(
            onClick = { importLauncher.launch(arrayOf("*/*")) },
            enabled = importState !is StrengthImportManager.State.Running,
            modifier = Modifier.padding(top = 8.dp)
        ) {
            Text(if (sessionCount > 0) "Обновить из файла" else "Выбрать файл журнала")
        }

        TextButton(onClick = { showHelp = !showHelp }) {
            Text(if (showHelp) "Скрыть подробности" else "Какой файл нужен")
        }
        if (showHelp) {
            Text(
                text = "Обычный .txt журнала, где каждая тренировка начинается строкой с датой и " +
                    "временем, дальше идут упражнения и подходы вида «1. 60кг • 8x». Кодировка " +
                    "определяется сама (UTF-8 или windows-1251). Все упражнения сохраняются, но " +
                    "на «Трендах» рисуются только базовые — остальные лежат в базе и " +
                    "попадают в экспорт.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private enum class ZeppUiState { LOGGED_OUT, LOGGED_IN }

/**
 * The scale card: where weigh-ins come from, whether they can be read, and the switch for
 * the one thing this app writes to Garmin - pushing those weigh-ins in.
 *
 * The primary source is Health Connect, fed by Zepp Life through Google Fit - no login
 * here, only a Health Connect permission, so the card's job is mostly diagnosis: is weight
 * readable, and has anyone actually written weight into Health Connect lately. The Zepp
 * Life cloud login is kept as an optional, folded-away second source.
 */
@Composable
private fun ScaleSection(app: FitnessSummaryApp) {
    val scope = rememberCoroutineScope()
    var refreshKey by remember { mutableIntStateOf(0) }
    var hcReadable by remember { mutableStateOf(false) }
    var weightWriters by remember { mutableStateOf<List<String>?>(null) }
    val hcAvailable = remember(refreshKey) { app.healthConnect.isAvailable }

    LaunchedEffect(refreshKey) {
        hcReadable = app.scaleSync.healthConnectReadable()
        weightWriters = if (hcReadable) {
            app.healthScaleReader.weightWriters(java.time.Instant.now().minus(java.time.Duration.ofDays(365)))
        } else null
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = app.healthConnect.requestPermissionsContract()
    ) {
        refreshKey++
        app.launchPersistent { if (app.scaleSync.hasAnySource()) app.scaleSync.sync() }
    }

    var uploadToGarmin by remember { mutableStateOf(app.scaleSync.uploadToGarmin) }
    var showHelp by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }
    var archivePassword by remember { mutableStateOf("") }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            app.launchPersistent { app.scaleSync.importFrom(uri, archivePassword.takeIf { it.isNotBlank() }) }
        }
    }
    var showZepp by remember { mutableStateOf(app.zeppAuth.isLoggedIn) }
    val syncState by app.scaleSync.state.collectAsState()
    val count by remember { app.database.scaleMeasurementDao().observeCount() }.collectAsState(initial = 0)
    val latest by remember { app.database.scaleMeasurementDao().observeLatest() }.collectAsState(initial = null)
    val coverage by remember { app.database.scaleMeasurementDao().observeSourceCoverage() }.collectAsState(initial = emptyList())
    val palette = metricPalette()

    InfoCard(title = "Весы · вес и состав тела") {
        Text("Вес и состав тела из доступных источников. История сохраняется отдельно от других показателей.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        ExpandableSection("Источники веса","Health Connect, Zepp Life и импорт") {
            Text("Доступны чтение Health Connect, подключение Zepp Life и импорт истории. Отправка веса в Garmin выполняется только при включённом переключателе ниже.")
        }

        // ---- Health Connect: readable? written? -----------------------------------
        when {
            !hcAvailable -> Text(
                text = "Health Connect недоступен на этом устройстве — см. секцию выше.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp)
            )
            !hcReadable -> {
                Row(modifier = Modifier.padding(top = 10.dp)) {
                    Chip(text = "Вес из Health Connect: доступ не выдан", color = palette.calories)
                }
                Button(
                    onClick = { permissionLauncher.launch(app.healthConnect.scalePermissions) },
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    Text("Разрешить чтение веса")
                }
                Text(
                    text = "Если окно с разрешениями не появляется — выдайте вес, жир, воду, костную " +
                        "массу, базовый обмен и рост этому приложению прямо в настройках Health Connect.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            else -> {
                Row(modifier = Modifier.padding(top = 10.dp)) {
                    Chip(text = "Вес из Health Connect: читается", color = positiveTextColor())
                }
                val writers = weightWriters
                if (writers != null) {
                    Text(
                        text = if (writers.isEmpty()) {
                            "За последний год в Health Connect никто не записал вес. Проверьте связку " +
                                "Zepp Life → Google Fit → Health Connect — шаги ниже."
                        } else {
                            "Вес в Health Connect пишут: " + writers.joinToString { appName(it) }
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (writers.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
        }

        TextButton(onClick = { showHelp = !showHelp }) {
            Text(if (showHelp) "Скрыть настройку связки" else "Как настроить связку Zepp Life → Health Connect")
        }
        if (showHelp) {
            Text(
                text = "1. Zepp Life → Профиль → Добавить аккаунты → Google Fit → войти в Google.\n" +
                    "2. Google Fit → Профиль → Настройки → «Синхронизировать с Health Connect» — включить.\n" +
                    "3. Health Connect → Разрешения приложений → Google Fit → разрешить запись веса " +
                    "(и жира, если есть).\n" +
                    "4. Встать на весы, открыть Zepp Life, затем Google Fit — данные доезжают до " +
                    "Health Connect с задержкой до нескольких часов.\n" +
                    "5. Здесь — «Разрешить чтение веса», затем «Синхронизировать». При возврате в Fitness App чтение веса запускается отдельно от Garmin.\n" +
                    "Google Fit передаёт из Zepp Life вес и обычно процент жира; остальные показатели " +
                    "состава тела по этому пути не проходят.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // ---- what we have ----------------------------------------------------------
        StatRow("Взвешиваний сохранено", count.toString())
        latest?.let { m ->
            StatRow(
                "Последнее",
                String.format(java.util.Locale.getDefault(), "%.1f кг", m.weightKg) + " · " + formatDateTime(m.timestampMillis)
            )
        }

        ExpandableSection("Свежесть источников веса", "Последние сохранённые измерения по источникам") {
            if (coverage.isEmpty()) Text("Измерения ещё не сохранены.")
            coverage.forEach { row ->
                val label = when (row.source) {
                    com.fitnessapp.summary.data.ScaleMeasurement.SOURCE_ZEPP -> "Zepp Life · прямой вход Xiaomi"
                    com.fitnessapp.summary.data.ScaleMeasurement.SOURCE_ZEPP_FILE -> "Zepp Life · импорт файла"
                    com.fitnessapp.summary.data.ScaleMeasurement.SOURCE_HEALTH_CONNECT ->
                        "Health Connect · " + appName(row.origin).ifBlank { "источник не указан" }
                    else -> row.source
                }
                StatRow(label, formatDateTime(row.latestMillis) + " · " + row.recordCount)
            }
            Text("Дата сохранённой записи не подтверждает свежесть облачного профиля. При входе через Google не используйте другой Xiaomi-аккаунт вместо действующего профиля Zepp Life.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        when (val state = syncState) {
            is ScaleSyncManager.State.Running -> Text(
                text = state.step,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
            is ScaleSyncManager.State.Success -> {
                Text(
                    text = buildString {
                        append("Новых взвешиваний: ${state.newMeasurements}")
                        if (state.uploadedToGarmin > 0) append(", отправлено в Garmin: ${state.uploadedToGarmin}")
                        if (state.pendingUpload > 0) append(", ждут отправки: ${state.pendingUpload}")
                        append(" (${formatTime(state.atMillis)})")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = positiveTextColor(),
                    modifier = Modifier.padding(top = 6.dp)
                )
                state.note?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            is ScaleSyncManager.State.Failed -> Text(
                text = state.reason,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 6.dp)
            )
            ScaleSyncManager.State.Idle -> Unit
        }

        // ---- Garmin push -----------------------------------------------------------
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            Text(
                text = "Отправлять вес в Garmin",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Switch(
                checked = uploadToGarmin,
                onCheckedChange = {
                    uploadToGarmin = it
                    app.scaleSync.uploadToGarmin = it
                }
            )
        }
        if (uploadToGarmin && !app.garminAuth.isLoggedIn) {
            Text(
                text = "Для отправки нужен вход в Garmin — секция выше.",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error
            )
        }

        val running = syncState is ScaleSyncManager.State.Running
        Button(
            onClick = { app.launchPersistent { app.scaleSync.sync() } },
            enabled = !running && (hcReadable || app.zeppAuth.isLoggedIn),
            modifier = Modifier.padding(top = 6.dp)
        ) {
            Text("Синхронизировать")
        }

        // ---- import of the Zepp Life data export -----------------------------------
        TextButton(onClick = { showImport = !showImport }) {
            Text(if (showImport) "Скрыть импорт истории" else "Импорт всей истории из файла Zepp Life")
        }
        if (showImport) {
            Text(
                text = "Health Connect отдаёт только то, что Google Fit переслал после подключения. " +
                    "Всю историю до этого можно взять из выгрузки Zepp Life:\n" +
                    "1. Zepp Life → Профиль → ⚙ Настройки → Аккаунт и безопасность → Экспорт данных.\n" +
                    "2. На почту аккаунта придёт архив .zip и пароль к нему — сохраните архив в телефон.\n" +
                    "3. Введите пароль ниже и выберите этот .zip (или файл BODY_*.csv, если распаковали сами).\n" +
                    "Совпадающие измерения сверяются по времени и весу. Из выгрузки " +
                    "приходят вес, ИМТ, жир, вода, костная масса, мышечная масса, базовый обмен и " +
                    "висцеральный жир; белка, оценки тела и импеданса в файле нет.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = archivePassword,
                onValueChange = { archivePassword = it },
                label = { Text("Пароль архива (из письма Zepp)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            )
            Button(
                onClick = { importLauncher.launch(arrayOf("*/*")) },
                enabled = !running,
                modifier = Modifier.padding(top = 8.dp)
            ) {
                Text("Выбрать файл выгрузки")
            }
        }

        // ---- optional: Zepp Life cloud directly ------------------------------------
        TextButton(onClick = { showZepp = !showZepp }) {
            Text(if (showZepp) "Скрыть Zepp Life напрямую" else "Zepp Life напрямую (необязательно)")
        }
        if (showZepp) {
            ZeppLoginBlock(app, scope)
        }
    }
}

/** Human names for the packages that commonly write weight into Health Connect. */
/**
 * Garmin's sport-profile key as a zone-ladder heading. Not [garminSportName]: "DEFAULT" is
 * not a sport, it is "everything else", and humanising it to "Default" would read as one.
 */
private fun zoneProfileName(sport: String): String = when (sport.uppercase()) {
    "DEFAULT" -> "По умолчанию (всё, кроме перечисленного ниже)"
    "RUNNING" -> "Бег"
    "CYCLING" -> "Велосипед"
    "SWIMMING" -> "Плавание"
    else -> garminSportName(sport)
}

/** Garmin's own words for how it derived a ladder. */
private fun zoneMethodName(method: String): String = when (method.uppercase()) {
    "HR_RESERVE" -> "от резерва ЧСС"
    "PERCENT_MAX_HR", "MAX_HR", "PERCENT_MAX" -> "от максимального пульса"
    "LACTATE_THRESHOLD" -> "от лактатного порога"
    else -> method.ifBlank { "способ не указан" }
}

private fun appName(packageName: String): String = when (packageName) {
    "com.google.android.apps.fitness" -> "Google Fit"
    "com.xiaomi.hm.health" -> "Zepp Life"
    "com.huami.watch.hmwatchmanager" -> "Zepp"
    "com.xiaomi.wearable" -> "Mi Fitness"
    "com.garmin.android.apps.connectmobile" -> "Garmin Connect"
    "com.fitbit.FitbitMobile" -> "Fitbit"
    "com.sec.android.app.shealth" -> "Samsung Health"
    "com.google.android.apps.healthdata" -> "Health Connect"
    else -> packageName
}

private fun formatDateTime(millis: Long): String =
    java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("d MMM HH:mm", java.util.Locale("ru")))

/**
 * Direct login to the Zepp Life cloud (scale/ZeppAuthClient.kt) - the optional second
 * source. Two facts the user must know before pressing "Войти", both stated here: logging
 * in signs the phone's Zepp Life app out (Xiaomi keeps one session per app), and a Xiaomi
 * account with 2FA or a captcha challenge cannot be logged into from here.
 */
@Composable
private fun ZeppLoginBlock(app: FitnessSummaryApp, scope: kotlinx.coroutines.CoroutineScope) {
    var uiState by remember {
        mutableStateOf(if (app.zeppAuth.isLoggedIn) ZeppUiState.LOGGED_IN else ZeppUiState.LOGGED_OUT)
    }
    var account by remember { mutableStateOf(app.zeppAuth.savedAccount.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    Text(
        text = "Чтение из облака Zepp Life по аккаунту Xiaomi даёт полный состав тела (белок, " +
            "оценка тела, импеданс), но не обязательно: вес и жир приходят и через Health Connect. " +
            "Внимание: вход здесь разлогинит Zepp Life на телефоне — Xiaomi держит одну сессию на " +
            "приложение. Эта форма не поддерживает вход Google. Если ваш профиль создан через Google, не заменяйте его другим аккаунтом Xiaomi: используйте разрешённый экспорт из текущего профиля или Health Connect. Аккаунт с двухфакторной защитой или капчей войти отсюда не сможет.",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    errorText?.let {
        Text(
            text = it,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 8.dp)
        )
    }

    when (uiState) {
        ZeppUiState.LOGGED_OUT -> {
            OutlinedTextField(
                value = account,
                onValueChange = { account = it },
                label = { Text("Аккаунт Xiaomi (email или телефон)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Пароль Xiaomi") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            )
            Button(
                onClick = {
                    errorText = null
                    busy = true
                    scope.launch {
                        when (val result = app.zeppAuth.login(account.trim(), password)) {
                            is ZeppLoginResult.Success -> {
                                password = ""
                                uiState = ZeppUiState.LOGGED_IN
                                app.launchPersistent { app.scaleSync.sync() }
                            }
                            is ZeppLoginResult.Failed -> errorText = "Не удалось войти: ${result.reason}"
                        }
                        busy = false
                    }
                },
                enabled = !busy && account.isNotBlank() && password.isNotBlank(),
                modifier = Modifier.padding(top = 10.dp)
            ) {
                Text(if (busy) "Вхожу..." else "Войти через Xiaomi")
            }
        }

        ZeppUiState.LOGGED_IN -> {
            StatRow("Аккаунт Zepp Life", app.zeppAuth.savedAccount ?: "Xiaomi")
            TextButton(
                onClick = {
                    app.zeppAuth.logout()
                    uiState = ZeppUiState.LOGGED_OUT
                    account = ""
                }
            ) {
                Text("Выйти из Zepp Life")
            }
        }
    }
}
