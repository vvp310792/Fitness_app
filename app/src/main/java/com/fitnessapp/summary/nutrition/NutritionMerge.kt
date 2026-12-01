package com.fitnessapp.summary.nutrition

import org.json.JSONObject

/** Pure conflict/ack rules. A server acknowledgement never erases an edit made in flight. */
object NutritionMerge {
    fun wireRecord(owner: String, j: JSONObject): NutritionRecord {
        val kind = j.getString("kind")
        require(kind in setOf("meal", "day", "recipe", "profile", "target_decision"))
        val id = j.getString("id")
        require(id.isNotBlank() && id.length <= 128)
        val revision = j.getLong("revision")
        require(revision > 0)
        val payload = j.getJSONObject("payload")
        val deleted = j.optBoolean("deleted", false)
        if (!deleted) when (kind) {
            "meal" -> NutritionJson.meal(payload, id)
            "day" -> { require(id == payload.getString("date")); java.time.LocalDate.parse(id) }
            "recipe" -> NutritionJson.recipe(payload, id)
            "profile" -> { require(id == "default"); NutritionJson.profile(payload) }
            "target_decision" -> NutritionAdaptiveJson.decision(payload, id)
        }
        return NutritionRecord(owner, kind, id, payload.optString("date", ""), payload.toString(),
            revision = revision, dirty = false, deleted = deleted)
    }

    fun acknowledge(current: NutritionRecord, mutation: NutritionMutation, remote: NutritionRecord): NutritionRecord {
        require(current.ownerId == mutation.ownerId && current.ownerId == remote.ownerId)
        require(current.kind == remote.kind && current.id == remote.id && mutation.recordId == current.id && mutation.kind == current.kind)
        require(remote.revision >= current.revision && remote.revision > mutation.baseRevision)
        return if (current.localGeneration == mutation.localGeneration) {
            remote.copy(localGeneration = current.localGeneration, editGeneration = current.editGeneration, dirty = false, conflictJson = null)
        } else {
            current.copy(revision = remote.revision, dirty = true, conflictJson = null)
        }
    }

    fun receive(current: NutritionRecord?, remote: NutritionRecord, remoteJson: String): NutritionRecord {
        if (current == null) return remote
        require(current.ownerId == remote.ownerId && current.kind == remote.kind && current.id == remote.id)
        if (remote.revision <= current.revision) return current
        return if (current.dirty) current.copy(conflictJson = remoteJson)
        else {
            remote.copy(localGeneration = current.localGeneration + 1,
                editGeneration = NutritionMealEdits.nextGeneration(current, current.kind, current.id, remote.payloadJson, remote.deleted))
        }
    }
}
