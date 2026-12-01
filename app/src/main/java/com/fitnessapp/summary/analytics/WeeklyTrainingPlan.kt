package com.fitnessapp.summary.analytics

import org.json.JSONArray
import org.json.JSONObject

data class PlannedTrainingDay(val weekday: Int, val morning: String, val evening: String)

/**
 * Недельный план — намерение, а не факт. Живёт отдельно от архива тренировок: не в Room,
 * не в зеркале, не в метриках (см. plan/ и docs/TRAINING_PLAN_SYNC.md).
 *
 * Один и тот же формат payload у файла импорта, у редактора в приложении и у документа
 * Firestore — поэтому правило проверки одно, и ПК (tools/training_plan_contract.py)
 * повторяет его же.
 */
data class WeeklyTrainingPlan(val title: String, val days: List<PlannedTrainingDay>, val note: String) {

    /**
     * Детерминированный JSON. Свой сериализатор, а не JSONObject.toString(): у org.json
     * из android.jar порядок ключей — порядок вставки, у upstream — хеш-таблица, и одна и
     * та же запись давала бы разные байты (и разный sha256) на телефоне и в JVM-тесте.
     */
    fun encode(): String = buildString {
        append("{\"schemaVersion\":").append(SCHEMA_VERSION)
        append(",\"title\":").append(quote(title))
        append(",\"note\":").append(quote(note))
        append(",\"days\":[")
        days.forEachIndexed { i, d ->
            if (i > 0) append(',')
            append("{\"weekday\":").append(d.weekday)
            append(",\"morning\":").append(quote(d.morning))
            append(",\"evening\":").append(quote(d.evening)).append('}')
        }
        append("]}")
    }

    sealed class Parse {
        data class Ok(val plan: WeeklyTrainingPlan) : Parse()
        data class Invalid(val reason: String) : Parse()
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_BYTES = 65536
        const val MAX_TITLE = 120
        const val MAX_NOTE = 1500
        const val MAX_SLOT = 240

        fun decode(raw: String?): WeeklyTrainingPlan? = (parse(raw) as? Parse.Ok)?.plan

        /**
         * Причина отказа нужна редактору и импорту: «не удалось» без причины заставляет
         * человека угадывать, какое из семи правил он нарушил.
         *
         * Пустые утро/вечер/заметка допустимы (пустой слот = ничего не запланировано), но
         * ключ обязан быть строкой: отсутствующее поле — это скорее опечатка в имени, чем
         * осознанный отдых, и молча прочитать её как отдых значило бы потерять занятие.
         */
        fun parse(raw: String?): Parse {
            if (raw == null) return Parse.Invalid("Пустой файл")
            if (raw.toByteArray(Charsets.UTF_8).size > MAX_BYTES) return Parse.Invalid("Файл больше 64 КБ")
            return try {
                val root = JSONObject(raw)
                val version = root.opt("schemaVersion")
                if (version !is Number || version.toDouble() != SCHEMA_VERSION.toDouble())
                    return Parse.Invalid("Неподдерживаемая версия формата (нужна schemaVersion = 1)")
                val title = text(root, "title", MAX_TITLE, required = true)
                    ?: return Parse.Invalid("Нет названия плана или оно длиннее $MAX_TITLE знаков")
                val note = text(root, "note", MAX_NOTE, required = false)
                    ?: return Parse.Invalid("Заметка должна быть строкой не длиннее $MAX_NOTE знаков")
                val rows = root.opt("days") as? JSONArray ?: return Parse.Invalid("Нет списка дней")
                if (rows.length() != 7) return Parse.Invalid("Дней должно быть ровно 7, а не ${rows.length()}")
                val days = ArrayList<PlannedTrainingDay>(7)
                for (i in 0 until rows.length()) {
                    val row = rows.opt(i) as? JSONObject ?: return Parse.Invalid("День ${i + 1} — не объект")
                    val weekday = (row.opt("weekday") as? Number)?.takeIf { it.toDouble() == it.toInt().toDouble() }
                        ?.toInt()?.takeIf { it in 1..7 }
                        ?: return Parse.Invalid("День ${i + 1}: weekday должен быть целым от 1 до 7")
                    val morning = text(row, "morning", MAX_SLOT, required = false)
                        ?: return Parse.Invalid("День $weekday: утро — строка не длиннее $MAX_SLOT знаков")
                    val evening = text(row, "evening", MAX_SLOT, required = false)
                        ?: return Parse.Invalid("День $weekday: вечер — строка не длиннее $MAX_SLOT знаков")
                    days += PlannedTrainingDay(weekday, morning, evening)
                }
                days.sortBy { it.weekday }
                if (days.map { it.weekday } != (1..7).toList()) return Parse.Invalid("Каждый день недели должен быть ровно один раз")
                Parse.Ok(WeeklyTrainingPlan(title, days, note))
            } catch (_: Exception) {
                Parse.Invalid("Это не JSON плана")
            }
        }

        /** Пустой план-заготовка для «Создать план»: семь пустых дней, человек заполняет сам. */
        fun blank(title: String = "Мой план"): WeeklyTrainingPlan =
            WeeklyTrainingPlan(title, (1..7).map { PlannedTrainingDay(it, "", "") }, "")

        /** Управляющие символы отвергаются: они невидимы в редакторе и ломают сверку на ПК. */
        private fun text(obj: JSONObject, key: String, max: Int, required: Boolean): String? {
            val value = (obj.opt(key) as? String)?.trim() ?: return null
            if (value.length > max) return null
            if (value.any { it < ' ' && it != '\n' }) return null
            if (required && value.isEmpty()) return null
            return value
        }

        internal fun quote(s: String): String = buildString {
            append('"')
            for (c in s) when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (c < ' ') append(String.format("\\u%04x", c.code)) else append(c)
            }
            append('"')
        }
    }
}
