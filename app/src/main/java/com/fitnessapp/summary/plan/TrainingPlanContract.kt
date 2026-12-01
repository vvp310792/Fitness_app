package com.fitnessapp.summary.plan

import com.fitnessapp.summary.analytics.WeeklyTrainingPlan
import java.security.MessageDigest

/**
 * Документ плана в облаке: `users/{uid}/training_plan/current`.
 *
 * Тот же контракт реализует ПК (tools/training_plan_contract.py) — описание полей и правил
 * в docs/TRAINING_PLAN_SYNC.md. Любая правка здесь — правка и там.
 */
object TrainingPlanContract {
    const val COLLECTION = "training_plan"
    const val DOCUMENT = "current"
    const val DOC_SCHEMA_VERSION = 1L

    const val F_SCHEMA = "schemaVersion"
    const val F_OWNER = "ownerUid"
    const val F_REVISION = "revision"
    const val F_PAYLOAD = "payloadJson"
    const val F_SHA = "sha256"
    const val F_UPDATED_AT = "updatedAtMillis"
    const val F_UPDATED_BY = "updatedBy"

    const val BY_APP = "app"
    const val BY_PC = "pc"

    fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** Поля документа для записи. Ревизию выбирает вызывающий (ожидаемая + 1), не сервер. */
    fun toFields(uid: String, revision: Long, plan: WeeklyTrainingPlan, nowMillis: Long, by: String): Map<String, Any> {
        val payload = plan.encode()
        return mapOf(
            F_SCHEMA to DOC_SCHEMA_VERSION,
            F_OWNER to uid,
            F_REVISION to revision,
            F_PAYLOAD to payload,
            F_SHA to sha256(payload),
            F_UPDATED_AT to nowMillis,
            F_UPDATED_BY to by,
        )
    }

    sealed class Read {
        object Missing : Read()
        data class Ok(val remote: RemotePlan) : Read()
        /** Документ есть, но не прошёл проверку. Его нельзя ни показать, ни молча перезаписать. */
        data class Rejected(val reason: String, val revision: Long?) : Read()
    }

    /**
     * Разбор документа из карты полей (Firestore отдаёт `Map<String, Any?>`). Чистая функция —
     * сюда дотягивается JVM-тест. Владелец сверяется с путём: чужой ownerUid в своей папке —
     * это или ошибка писателя, или копия чужого документа, и в обоих случаях не наш план.
     */
    fun fromFields(uid: String, fields: Map<String, Any?>?): Read {
        if (fields == null) return Read.Missing
        val revision = (fields[F_REVISION] as? Number)?.toLong()
        fun reject(reason: String) = Read.Rejected(reason, revision)
        if ((fields[F_SCHEMA] as? Number)?.toLong() != DOC_SCHEMA_VERSION) return reject("неизвестная версия документа")
        if (fields[F_OWNER] != uid) return reject("документ принадлежит другому владельцу")
        if (revision == null || revision < 1) return reject("нет ревизии")
        val payload = fields[F_PAYLOAD] as? String ?: return reject("нет плана")
        val sha = fields[F_SHA] as? String ?: return reject("нет контрольной суммы")
        if (sha256(payload) != sha) return reject("контрольная сумма не совпала")
        val plan = when (val p = WeeklyTrainingPlan.parse(payload)) {
            is WeeklyTrainingPlan.Parse.Ok -> p.plan
            is WeeklyTrainingPlan.Parse.Invalid -> return reject("план не прошёл проверку: ${p.reason}")
        }
        return Read.Ok(
            RemotePlan(
                revision = revision,
                plan = plan,
                updatedAtMillis = (fields[F_UPDATED_AT] as? Number)?.toLong() ?: 0L,
                updatedBy = fields[F_UPDATED_BY] as? String ?: "",
            )
        )
    }
}

data class RemotePlan(
    val revision: Long,
    val plan: WeeklyTrainingPlan,
    val updatedAtMillis: Long,
    val updatedBy: String,
)
