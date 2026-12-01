package com.fitnessapp.summary.plan

import com.fitnessapp.summary.analytics.WeeklyTrainingPlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** То, что видит карточка: состояние текущего владельца плюс то, о чём ей нужно спросить. */
data class PlanView(
    val scope: PlanScope,
    val state: LocalPlanState,
    val syncing: Boolean = false,
    /** Есть план, созданный без входа, который можно перенести в аккаунт. */
    val localPlanWaiting: Boolean = false,
    val message: String? = null,
)

/**
 * Единственная точка правки плана. Хранит по владельцу, синхронизирует автоматически.
 *
 * Владелец берётся из `currentUid()` в момент каждой операции, а результат сетевого шага
 * пишется в пространство того владельца, для которого шаг начинался, — даже если за время
 * запроса вход сменился. Так ответ облака одного аккаунта никогда не попадает в кэш другого.
 */
class TrainingPlanRepository(
    private val cache: PlanCacheStore,
    private val remote: PlanRemote?,
    private val currentUid: () -> String?,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val _view = MutableStateFlow(viewFor(scopeNow()))
    val view: StateFlow<PlanView> = _view.asStateFlow()

    private fun scopeNow(): PlanScope = currentUid()?.takeIf { it.isNotBlank() }?.let { PlanScope.Owner(it) } ?: PlanScope.Local

    private fun viewFor(scope: PlanScope, syncing: Boolean = false, message: String? = null) = PlanView(
        scope = scope,
        state = cache.read(scope),
        syncing = syncing,
        localPlanWaiting = scope is PlanScope.Owner && cache.read(PlanScope.Local).plan != null,
        message = message,
    )

    /** Перечитать кэш для текущего входа — вызывается при смене аккаунта. */
    fun refresh(message: String? = null) {
        _view.value = viewFor(scopeNow(), message = message)
        requestSync()
    }

    /** One application-scoped consumer. A save/auth change requests immediate reconciliation;
     * periodic server reads also pick up PC edits and retry after reconnect. */
    fun requestSync() { requests.trySend(Unit) }

    suspend fun runAutomaticSync(pollMillis: Long = 60_000L) {
        require(pollMillis > 0L)
        requestSync()
        while (currentCoroutineContext().isActive) {
            withTimeoutOrNull(pollMillis) { requests.receive() }
            val owner = scopeNow()
            try {
                if (owner !is PlanScope.Owner || remote == null || cache.read(owner).conflict != null) continue
                sync()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                finish(owner, "Ошибка синхронизации; повторим попытку")
            }
        }
    }

    /**
     * Сохранить план из редактора или файла. Проверка — тем же правилом, что импорт и облако:
     * план проходит через encode → parse, поэтому длины, пустое название и управляющие
     * символы ловятся одинаково, откуда бы план ни пришёл. Возвращает причину отказа или null.
     */
    fun save(plan: WeeklyTrainingPlan, expectedScope: PlanScope = scopeNow(), expectedState: LocalPlanState? = null): String? {
        val checked = when (val p = WeeklyTrainingPlan.parse(plan.encode())) {
            is WeeklyTrainingPlan.Parse.Ok -> p.plan
            is WeeklyTrainingPlan.Parse.Invalid -> return p.reason
        }
        val scope = scopeNow()
        if (scope != expectedScope) return "Аккаунт сменился; правка не сохранена"
        val current = cache.read(scope)
        if (expectedState != null && (current.plan != expectedState.plan ||
                current.baseRevision != expectedState.baseRevision || current.conflict != expectedState.conflict)) {
            return "План изменился во время редактирования. Скопируйте свои правки и откройте актуальный план."
        }
        try { cache.write(scope, PlanSyncEngine.edit(current, checked)) }
        catch (_: Exception) { return "Не удалось сохранить план на телефоне" }
        refresh(if (scope is PlanScope.Owner) "Сохранено на телефоне, ещё не отправлено" else "Сохранено на телефоне")
        return null
    }

    fun importJson(raw: String?, expectedScope: PlanScope = scopeNow(), expectedState: LocalPlanState? = null): String? = when (val p = WeeklyTrainingPlan.parse(raw)) {
        is WeeklyTrainingPlan.Parse.Ok -> save(p.plan, expectedScope, expectedState)
        is WeeklyTrainingPlan.Parse.Invalid -> p.reason
    }

    /**
     * Перенести план «без входа» в текущий аккаунт — только по кнопке. Если в аккаунте уже
     * есть свой план, он заменяется как обычная локальная правка и при синке проходит ту
     * же проверку ревизии, то есть чужую облачную правку не затрёт молча.
     */
    fun adoptLocalIntoAccount(expectedScope: PlanScope = scopeNow()): String? {
        if (expectedScope != scopeNow()) return "Аккаунт сменился; план не перенесён"
        val scope = scopeNow() as? PlanScope.Owner ?: return "Сначала войдите в аккаунт"
        val local = cache.read(PlanScope.Local).plan ?: return "Плана без входа нет"
        try {
            cache.write(scope, PlanSyncEngine.edit(cache.read(scope), local))
        } catch (_: Exception) {
            return "Не удалось сохранить план в аккаунте"
        }
        // Never lose the original if clearing the unowned copy fails.
        try { cache.write(PlanScope.Local, LocalPlanState()) }
        catch (_: Exception) {
            refresh()
            return "Копия в аккаунте сохранена, локальная копия тоже сохранена"
        }
        refresh("План перенесён в аккаунт, ещё не отправлен")
        return null
    }

    fun keepMine(expectedScope: PlanScope = scopeNow()) = resolve(expectedScope) { PlanSyncEngine.keepMine(it) }
    fun takeTheirs(expectedScope: PlanScope = scopeNow()) = resolve(expectedScope) { PlanSyncEngine.takeTheirs(it, now()) }

    private fun resolve(expectedScope: PlanScope, change: (LocalPlanState) -> LocalPlanState) {
        val scope = scopeNow()
        if (scope != expectedScope) return
        try {
            cache.write(scope, change(cache.read(scope)))
            refresh()
        } catch (_: Exception) {
            refresh("Не удалось сохранить выбор")
        }
    }

    /** Один проход синхронизации. Без входа и без облака — честный отказ, а не тихий no-op. */
    suspend fun sync(): String = mutex.withLock {
        val scope = scopeNow()
        if (scope !is PlanScope.Owner) return finish(scope, "План хранится только на этом телефоне — войдите, чтобы синхронизировать")
        val api = remote ?: return finish(scope, "Облако не настроено в этой сборке")
        _view.value = viewFor(scope, syncing = true)
        val uid = scope.uid
        // Две попытки: вторая нужна, только если документ исчез между чтением и записью.
        repeat(2) {
            val local = cache.read(scope)
            if (local.conflict != null) return finish(scope, "Есть конфликт — выберите, какой план оставить")
            val remoteNow = when (val r = api.read(uid)) {
                is RemoteRead.Ok -> r.remote
                is RemoteRead.Rejected -> return fail(scope, "Облачный план не прошёл проверку: ${r.reason}")
                is RemoteRead.Failed -> return fail(scope, failText(r.reason, r.offline))
            }
            // Правка из редактора не ждёт мьютекса синка: если она пришла, пока шёл запрос,
            // решение по старой копии её бы затёрло. Отступаем — следующее нажатие решит заново.
            val decision = PlanSyncEngine.reconcile(local, remoteNow)
            if (cache.read(scope) != local) {
                return finish(scope, EDITED_DURING_SYNC)
            }
            when (val d = decision) {
                PlanDecision.Noop -> {
                    if (local.plan != null) cache.write(scope, local.copy(lastError = null, lastSyncedAtMillis = now()))
                    return finish(scope, if (local.plan == null) "В облаке плана нет" else "План совпадает с облаком")
                }
                is PlanDecision.Adopt -> {
                    cache.write(scope, PlanSyncEngine.adopt(local, d.remote, now()))
                    return finish(scope, "Загружен план из облака (версия ${d.remote.revision})")
                }
                is PlanDecision.Conflict -> {
                    cache.write(scope, local.copy(conflict = d.remote, lastError = null))
                    return finish(scope, "План изменился в другом месте — выберите, какой оставить")
                }
                is PlanDecision.Push -> {
                    val plan = local.plan ?: return finish(scope, "Нечего отправлять")
                    when (val w = api.compareAndSet(uid, d.expectedRevision, plan)) {
                        is RemoteWrite.Written -> {
                            val cur = cache.read(scope)
                            if (cur.plan == plan) {
                                cache.write(scope, PlanSyncEngine.pushed(cur, w.revision, now()))
                                return finish(scope, "Отправлено (версия ${w.revision})")
                            }
                            // Пока шла запись, план правили ещё раз: новая правка лежит поверх
                            // только что записанной ревизии и остаётся неотправленной.
                            cache.write(scope, cur.copy(baseRevision = w.revision, dirty = true, lastSyncedAtMillis = now()))
                            return finish(scope, "Отправлено (версия ${w.revision}); новая правка ещё не отправлена")
                        }
                        is RemoteWrite.Conflict -> {
                            if (cache.read(scope) != local) return finish(scope, EDITED_DURING_SYNC)
                            val current = w.current
                            if (current == null) {
                                // Документ удалили: правка уходит первой ревизией на следующем круге.
                                cache.write(scope, local.copy(baseRevision = 0L))
                            } else if (current.plan == plan) {
                                cache.write(scope, PlanSyncEngine.adopt(local, current, now()))
                                return finish(scope, "План уже в облаке (версия ${current.revision})")
                            } else {
                                cache.write(scope, local.copy(conflict = current, lastError = null))
                                return finish(scope, "План изменился в другом месте — выберите, какой оставить")
                            }
                        }
                        is RemoteWrite.Rejected -> return fail(scope, "Облачный план не прошёл проверку: ${w.reason}")
                        is RemoteWrite.Failed -> return fail(scope, failText(w.reason, w.offline))
                    }
                }
            }
        }
        fail(scope, "Не удалось отправить: документ в облаке менялся во время синхронизации")
    }

    private companion object {
        const val EDITED_DURING_SYNC = "План изменён; автоматическая синхронизация будет повторена"
    }

    private fun failText(reason: String, offline: Boolean) =
        if (offline) "Нет связи — план сохранён на телефоне и не отправлен" else "Не отправлено: $reason"

    private fun fail(scope: PlanScope, text: String): String {
        cache.write(scope, cache.read(scope).copy(lastError = text))
        return finish(scope, text)
    }

    private fun finish(scope: PlanScope, text: String): String {
        // Если за время синка вошли в другой аккаунт, показываем его кэш, а не итог чужого.
        val current = scopeNow()
        _view.value = viewFor(current, message = if (current == scope) text else null)
        return text
    }
}
