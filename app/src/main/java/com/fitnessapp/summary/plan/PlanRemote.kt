package com.fitnessapp.summary.plan

import com.fitnessapp.summary.analytics.WeeklyTrainingPlan
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout

sealed class RemoteRead {
    data class Ok(val remote: RemotePlan?) : RemoteRead()
    data class Rejected(val reason: String) : RemoteRead()
    data class Failed(val reason: String, val offline: Boolean) : RemoteRead()
}

sealed class RemoteWrite {
    data class Written(val revision: Long) : RemoteWrite()
    /** В облаке уже не та ревизия, которую ожидали: правку нельзя записывать вслепую. */
    data class Conflict(val current: RemotePlan?) : RemoteWrite()
    data class Rejected(val reason: String) : RemoteWrite()
    data class Failed(val reason: String, val offline: Boolean) : RemoteWrite()
}

/** Облачная сторона плана. Каждая операция — для явно названного владельца. */
interface PlanRemote {
    suspend fun read(uid: String): RemoteRead
    suspend fun compareAndSet(uid: String, expectedRevision: Long, plan: WeeklyTrainingPlan): RemoteWrite
}

/**
 * `users/{uid}/training_plan/current` через Firebase Auth приложения. Новых правил Firestore
 * не требует: действующее `users/{uid}/{document=**}` уже пускает только владельца.
 *
 * Запись — транзакция «сравнить и записать» по ревизии, а не set(): set() молча затёр бы
 * правку, сделанную на другом устройстве или с ПК. Без сети транзакция падает (она
 * требует сервер), и это нужное поведение: правка остаётся в локальном кэше помеченной
 * как неотправленная, а не «отправленной в кэш Firestore», откуда ушла бы неизвестно когда.
 */
class FirestorePlanRemote(
    private val db: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
    private val now: () -> Long = System::currentTimeMillis,
) : PlanRemote {

    private fun ownerOk(uid: String) = uid.isNotBlank() && auth.currentUser?.uid == uid

    private fun doc(uid: String) = db.collection("users").document(uid)
        .collection(TrainingPlanContract.COLLECTION).document(TrainingPlanContract.DOCUMENT)

    override suspend fun read(uid: String): RemoteRead {
        if (!ownerOk(uid)) return RemoteRead.Failed("вход в аккаунт сменился", offline = false)
        return try {
            val snap = withTimeout(TIMEOUT) { doc(uid).get(Source.SERVER).await() }
            if (!ownerOk(uid)) return RemoteRead.Failed("вход в аккаунт сменился", offline = false)
            when (val r = TrainingPlanContract.fromFields(uid, if (snap.exists()) snap.data else null)) {
                TrainingPlanContract.Read.Missing -> RemoteRead.Ok(null)
                is TrainingPlanContract.Read.Ok -> RemoteRead.Ok(r.remote)
                is TrainingPlanContract.Read.Rejected -> RemoteRead.Rejected(r.reason)
            }
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            RemoteRead.Failed(describe(e), offline(e))
        }
    }

    override suspend fun compareAndSet(uid: String, expectedRevision: Long, plan: WeeklyTrainingPlan): RemoteWrite {
        if (!ownerOk(uid)) return RemoteWrite.Failed("вход в аккаунт сменился", offline = false)
        val ref = doc(uid)
        return try {
            withTimeout(TIMEOUT) {
                db.runTransaction { tx ->
                    val snap = tx.get(ref)
                    when (val r = TrainingPlanContract.fromFields(uid, if (snap.exists()) snap.data else null)) {
                        is TrainingPlanContract.Read.Rejected -> RemoteWrite.Rejected(r.reason)
                        TrainingPlanContract.Read.Missing ->
                            if (expectedRevision != 0L) RemoteWrite.Conflict(null) else write(tx, ref, uid, 1L, plan)
                        is TrainingPlanContract.Read.Ok ->
                            if (r.remote.revision != expectedRevision) RemoteWrite.Conflict(r.remote)
                            else write(tx, ref, uid, expectedRevision + 1, plan)
                    }
                }.await()
            }
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            RemoteWrite.Failed(describe(e), offline(e))
        }
    }

    private fun write(
        tx: com.google.firebase.firestore.Transaction,
        ref: com.google.firebase.firestore.DocumentReference,
        uid: String, revision: Long, plan: WeeklyTrainingPlan,
    ): RemoteWrite {
        tx.set(ref, TrainingPlanContract.toFields(uid, revision, plan, now(), TrainingPlanContract.BY_APP))
        return RemoteWrite.Written(revision)
    }

    private fun offline(e: Exception): Boolean {
        val f = (e as? FirebaseFirestoreException) ?: (e.cause as? FirebaseFirestoreException)
        return e is kotlinx.coroutines.TimeoutCancellationException ||
            f?.code == FirebaseFirestoreException.Code.UNAVAILABLE ||
            f?.code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED
    }

    private fun describe(e: Exception): String {
        val f = (e as? FirebaseFirestoreException) ?: (e.cause as? FirebaseFirestoreException)
        return when {
            e is kotlinx.coroutines.TimeoutCancellationException -> "нет ответа от облака"
            f?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED -> "облако отказало в доступе"
            f != null -> "ошибка облака: ${f.code}"
            else -> e.javaClass.simpleName
        }
    }

    private companion object {
        const val TIMEOUT = 30_000L
    }
}
