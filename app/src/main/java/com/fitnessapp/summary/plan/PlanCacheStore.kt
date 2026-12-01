package com.fitnessapp.summary.plan

import android.content.Context
import com.fitnessapp.summary.analytics.WeeklyTrainingPlan
import org.json.JSONObject

/** Минимальное хранилище строк: в приложении — SharedPreferences, в тестах — карта в памяти. */
interface PlanKeyValue {
    fun get(key: String): String?
    fun put(key: String, value: String?)
}

class InMemoryPlanKeyValue : PlanKeyValue {
    private val map = HashMap<String, String>()
    @Synchronized override fun get(key: String) = map[key]
    @Synchronized override fun put(key: String, value: String?) {
        if (value == null) map.remove(key) else map[key] = value
    }
    @Synchronized fun keys(): Set<String> = map.keys.toSet()
}

class SharedPrefsPlanKeyValue(context: Context, name: String = PREFS) : PlanKeyValue {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    override fun get(key: String): String? = prefs.getString(key, null)
    override fun put(key: String, value: String?) {
        // commit, а не apply: сразу после записи может прийти смена аккаунта, и отложенная
        // запись не должна пережить её в чужом пространстве.
        check(prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.commit()) { "Training plan cache write failed" }
    }

    companion object {
        const val PREFS = "training_plan_cache"
    }
}

/**
 * Кэш плана, разделённый по владельцам: ключ `state:uid:<uid>`, без входа — `state:local`.
 *
 * Разделение — не украшение. На одном телефоне можно выйти из одного аккаунта Google и войти
 * в другой; общий кэш показал бы второму человеку план первого и при синке отправил бы его
 * в чужую папку. Локальный план без входа живёт отдельно и попадает в аккаунт только по
 * явной кнопке (TrainingPlanRepository.adoptLocalIntoAccount).
 */
class PlanCacheStore(private val kv: PlanKeyValue) {

    fun read(scope: PlanScope): LocalPlanState =
        kv.get(key(scope))?.let { decodeState(it) } ?: LocalPlanState()

    fun write(scope: PlanScope, state: LocalPlanState) {
        kv.put(key(scope), if (state == LocalPlanState()) null else encodeState(state))
    }

    /**
     * Переносит план, импортированный первой версией карточки (prefs `weekly_training_plan`,
     * ключ `current`), в локальное пространство. В аккаунт он сам не уходит: у той версии не
     * было владельца, и решать, чей это план, должен человек.
     */
    fun migrateLegacy(legacyJson: String?): Boolean {
        val plan = WeeklyTrainingPlan.decode(legacyJson) ?: return false
        if (read(PlanScope.Local).plan != null) return false
        write(PlanScope.Local, LocalPlanState(plan = plan))
        return true
    }

    private fun key(scope: PlanScope) = when (scope) {
        PlanScope.Local -> "state:local"
        is PlanScope.Owner -> "state:uid:" + scope.uid
    }

    companion object {
        internal fun encodeState(s: LocalPlanState): String = JSONObject().apply {
            put("v", 1)
            s.plan?.let { put("plan", it.encode()) }
            put("baseRevision", s.baseRevision)
            put("dirty", s.dirty)
            put("lastSyncedAtMillis", s.lastSyncedAtMillis)
            s.lastError?.let { put("lastError", it) }
            s.conflict?.let { c ->
                put("conflict", JSONObject().apply {
                    put("revision", c.revision)
                    put("plan", c.plan.encode())
                    put("updatedAtMillis", c.updatedAtMillis)
                    put("updatedBy", c.updatedBy)
                })
            }
        }.toString()

        /** Испорченная запись кэша читается как пустая, а не роняет экран «Неделя». */
        internal fun decodeState(raw: String): LocalPlanState? = try {
            val o = JSONObject(raw)
            val conflict = o.optJSONObject("conflict")?.let { c ->
                WeeklyTrainingPlan.decode(c.optString("plan"))?.let { p ->
                    RemotePlan(c.optLong("revision"), p, c.optLong("updatedAtMillis"), c.optString("updatedBy"))
                }
            }
            LocalPlanState(
                plan = if (o.has("plan")) WeeklyTrainingPlan.decode(o.optString("plan")) else null,
                baseRevision = o.optLong("baseRevision"),
                dirty = o.optBoolean("dirty"),
                conflict = conflict,
                lastSyncedAtMillis = o.optLong("lastSyncedAtMillis"),
                lastError = if (o.has("lastError")) o.optString("lastError") else null,
            )
        } catch (_: Exception) {
            null
        }
    }
}

sealed class PlanScope {
    object Local : PlanScope()
    data class Owner(val uid: String) : PlanScope()
}
