package com.fitnessapp.summary.nutrition

/** The response may include both acknowledgements and a bounded pull page, each with full snapshots. */
internal object NutritionSyncLimits {
    private const val MAX_LOCAL_SNAPSHOT_BYTES = 1_900_000
    private const val MAX_REQUEST_BYTES = 4_000_000

    fun requireSnapshotFits(json: String) {
        if (json.toByteArray(Charsets.UTF_8).size > MAX_LOCAL_SNAPSHOT_BYTES) {
            throw NutritionFailure("snapshot_too_large",
                "Состав одной записи слишком велик. Разделите его на несколько приёмов пищи или сохранённых блюд.")
        }
    }

    fun batch(outbox: List<NutritionMutation>): List<NutritionMutation> {
        val selected = mutableListOf<NutritionMutation>()
        var total = 1024 // device ID, cursor and enclosing JSON
        for (mutation in outbox.take(2)) {
            val size = mutation.payloadJson.toByteArray(Charsets.UTF_8).size + 1024
            if (total + size > MAX_REQUEST_BYTES) break
            selected += mutation
            total += size
        }
        if (outbox.isNotEmpty() && selected.isEmpty()) {
            throw NutritionFailure("snapshot_too_large", "В очереди слишком большая запись. Исходные данные сохранены; уменьшите состав записи.")
        }
        return selected
    }
}
