package com.fitnessapp.summary.plan

import com.fitnessapp.summary.analytics.PlannedTrainingDay
import com.fitnessapp.summary.analytics.WeeklyTrainingPlan

// Обезличенные фикстуры: ни одного реального расписания, uid — заглушки.
internal const val UID_A = "test-owner-a"
internal const val UID_B = "test-owner-b"

internal fun plan(tag: String) =
    WeeklyTrainingPlan("План $tag", (1..7).map { PlannedTrainingDay(it, "утро $tag", "") }, "")

/**
 * Облако в памяти с той же семантикой, что FirestorePlanRemote: владелец должен совпасть с
 * текущим входом (как правило `request.auth.uid == uid`), запись — сравнение ревизии.
 */
internal class FakePlanRemote(private val signedIn: () -> String?) : PlanRemote {
    val docs = HashMap<String, Map<String, Any?>>()
    var offline = false
    var reads = 0
    var writes = 0
    /** Вызывается между чтением и записью — так тест подсовывает чужую правку. */
    var beforeWrite: (() -> Unit)? = null
    /** Вызывается внутри чтения — так тест меняет вход посреди синка. */
    var duringRead: (() -> Unit)? = null

    fun put(uid: String, revision: Long, p: WeeklyTrainingPlan, by: String = TrainingPlanContract.BY_PC) {
        docs[uid] = TrainingPlanContract.toFields(uid, revision, p, 1000L, by)
    }

    fun revision(uid: String) = (docs[uid]?.get(TrainingPlanContract.F_REVISION) as? Number)?.toLong()

    private fun denied(uid: String) = signedIn() != uid

    override suspend fun read(uid: String): RemoteRead {
        reads++
        val result = when {
            offline -> RemoteRead.Failed("нет связи", offline = true)
            denied(uid) -> RemoteRead.Failed("облако отказало в доступе", offline = false)
            else -> when (val r = TrainingPlanContract.fromFields(uid, docs[uid])) {
                TrainingPlanContract.Read.Missing -> RemoteRead.Ok(null)
                is TrainingPlanContract.Read.Ok -> RemoteRead.Ok(r.remote)
                is TrainingPlanContract.Read.Rejected -> RemoteRead.Rejected(r.reason)
            }
        }
        // Ответ уже собран сервером, а вход меняется, пока он летит обратно.
        duringRead?.invoke()
        return result
    }

    override suspend fun compareAndSet(uid: String, expectedRevision: Long, plan: WeeklyTrainingPlan): RemoteWrite {
        beforeWrite?.invoke()
        beforeWrite = null
        if (offline) return RemoteWrite.Failed("нет связи", offline = true)
        if (denied(uid)) return RemoteWrite.Failed("облако отказало в доступе", offline = false)
        return when (val r = TrainingPlanContract.fromFields(uid, docs[uid])) {
            is TrainingPlanContract.Read.Rejected -> RemoteWrite.Rejected(r.reason)
            TrainingPlanContract.Read.Missing ->
                if (expectedRevision != 0L) RemoteWrite.Conflict(null)
                else { writes++; put(uid, 1L, plan, TrainingPlanContract.BY_APP); RemoteWrite.Written(1L) }
            is TrainingPlanContract.Read.Ok ->
                if (r.remote.revision != expectedRevision) RemoteWrite.Conflict(r.remote)
                else { writes++; put(uid, expectedRevision + 1, plan, TrainingPlanContract.BY_APP); RemoteWrite.Written(expectedRevision + 1) }
        }
    }
}
