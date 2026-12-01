package com.fitnessapp.summary.plan

import com.fitnessapp.summary.analytics.WeeklyTrainingPlan

/**
 * Локальное состояние плана одного владельца (кэш на устройстве).
 *
 * `baseRevision` — ревизия облачного документа, от которой произошла локальная копия
 * (0 — ещё ни разу не синхронизировалась). Это и есть оптимистическая блокировка: запись
 * в облако разрешена только при «в облаке всё ещё baseRevision».
 */
data class LocalPlanState(
    val plan: WeeklyTrainingPlan? = null,
    val baseRevision: Long = 0L,
    val dirty: Boolean = false,
    val conflict: RemotePlan? = null,
    val lastSyncedAtMillis: Long = 0L,
    val lastError: String? = null,
)

sealed class PlanDecision {
    object Noop : PlanDecision()
    data class Push(val expectedRevision: Long) : PlanDecision()
    data class Adopt(val remote: RemotePlan) : PlanDecision()
    data class Conflict(val remote: RemotePlan) : PlanDecision()
}

/**
 * Решения синка — чистые функции без Firestore, поэтому покрыты JVM-тестами целиком.
 *
 * Главный принцип: ни одна сторона не затирает другую молча. Если здесь есть
 * неотправленная правка, а в облаке появилась другая ревизия с другим содержимым — это
 * конфликт, и выбирает человек. «Последний записавший побеждает», как у дневных сводок,
 * здесь неверно: там обе стороны — одно и то же чтение Health Connect, а план — ручной
 * текст, и потерянная правка не восстанавливается ниоткуда.
 */
object PlanSyncEngine {

    fun reconcile(local: LocalPlanState, remote: RemotePlan?): PlanDecision {
        val mine = local.plan
        if (remote == null) {
            // Документа нет: план ещё не отправлялся или документ удалили. Локальную копию
            // не выбрасываем — она уходит первой ревизией.
            return if (mine != null && (local.dirty || local.baseRevision > 0)) PlanDecision.Push(0L)
            else PlanDecision.Noop
        }
        if (mine == remote.plan) {
            // Содержимое совпало — отправлять нечего, достаточно запомнить ревизию.
            return if (local.dirty || local.baseRevision != remote.revision) PlanDecision.Adopt(remote)
            else PlanDecision.Noop
        }
        if (!local.dirty || mine == null) return PlanDecision.Adopt(remote)
        // Есть неотправленная правка, и содержимое расходится.
        return if (remote.revision == local.baseRevision) PlanDecision.Push(remote.revision)
        else PlanDecision.Conflict(remote)
    }

    fun adopt(local: LocalPlanState, remote: RemotePlan, now: Long) = local.copy(
        plan = remote.plan, baseRevision = remote.revision, dirty = false, conflict = null,
        lastSyncedAtMillis = now, lastError = null,
    )

    fun pushed(local: LocalPlanState, newRevision: Long, now: Long) = local.copy(
        baseRevision = newRevision, dirty = false, conflict = null, lastSyncedAtMillis = now, lastError = null,
    )

    /** Правка пользователя: всегда локально и сразу, отправка — отдельным шагом. */
    fun edit(local: LocalPlanState, plan: WeeklyTrainingPlan) =
        if (plan == local.plan) local else local.copy(plan = plan, dirty = true, lastError = null)

    /** «Оставить мой»: правка перебазируется на ревизию облака и при отправке её заменит. */
    fun keepMine(local: LocalPlanState): LocalPlanState {
        val remote = local.conflict ?: return local
        return local.copy(baseRevision = remote.revision, dirty = true, conflict = null, lastError = null)
    }

    /** «Взять из облака»: локальная правка отбрасывается по явному выбору. */
    fun takeTheirs(local: LocalPlanState, now: Long): LocalPlanState {
        val remote = local.conflict ?: return local
        return adopt(local, remote, now)
    }
}
