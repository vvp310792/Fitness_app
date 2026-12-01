package com.fitnessapp.summary.nutrition

/** Reference values are not measurements and never fill holes in a food's composition.
 * NAS/IOM adult 31–50 y reference groups, voluntarily selected by the user.
 * Sodium/potassium use the 2019 update; calcium/vitamin D use 2011.
 * See docs/NUTRITION_REFERENCES.md for exact sources and limits of comparison.
 */
data class NutrientDefinition(
    val id: String, val name: String, val unit: String, val group: String,
    val male: Double? = null, val female: Double? = null, val referenceKind: String = "RDA",
    val upper: Double? = null, val upperScope: String = "total", val note: String = "",
    val sourceUrl: String = NutritionReferences.DRI_URL
)

data class NutrientLimitNotice(val text: String, val exceeded: Boolean)

object NutritionReferences {
    const val DRI_URL = "https://www.nationalacademies.org/read/13050/chapter/24"
    const val POTASSIUM_URL = "https://ods.od.nih.gov/factsheets/Potassium-HealthProfessional/"
    const val SODIUM_URL = "https://www.nationalacademies.org/read/25353/chapter/15"
    const val VERSION = "NAS/IOM DRI 1997–2011; натрий и калий — NASEM 2019"

    val definitions = listOf(
        NutrientDefinition("energy_kcal", "Энергия", "kcal", "КБЖУ и клетчатка"),
        NutrientDefinition("protein_g", "Белки", "g", "КБЖУ и клетчатка"),
        NutrientDefinition("fat_g", "Жиры", "g", "КБЖУ и клетчатка"),
        NutrientDefinition("carbohydrate_g", "Углеводы, всего", "g", "КБЖУ и клетчатка", note = "USDA: общие углеводы, определённые по разности. Не складываются с усвояемыми углеводами."),
        NutrientDefinition("available_carbohydrate_g", "Усвояемые углеводы", "g", "КБЖУ и клетчатка", note = "Другая величина, чем общие углеводы USDA. Показывается отдельно."),
        NutrientDefinition("fiber_g", "Клетчатка", "g", "КБЖУ и клетчатка", 38.0, 25.0, "AI"),
        NutrientDefinition("sugars_g", "Сахара", "g", "Другие компоненты"),
        NutrientDefinition("starch_g", "Крахмал", "g", "Другие компоненты"),
        NutrientDefinition("saturated_fat_g", "Насыщенные жиры", "g", "Жирные кислоты"),
        NutrientDefinition("monounsaturated_fat_g", "Мононенасыщенные жиры", "g", "Жирные кислоты"),
        NutrientDefinition("polyunsaturated_fat_g", "Полиненасыщенные жиры", "g", "Жирные кислоты"),
        NutrientDefinition("cholesterol_mg", "Холестерин", "mg", "Другие компоненты"),
        NutrientDefinition("vitamin_a_rae_ug", "Витамин A, RAE", "ug", "Витамины", 900.0, 700.0,
            note = "Предел для витамина A относится к готовому ретинолу, а не к сумме RAE с каротиноидами."),
        NutrientDefinition("usda_1105", "Ретинол", "ug", "Витамины", upper = 3000.0,
            note = "Верхний предел NAS относится только к готовому витамину A."),
        NutrientDefinition("vitamin_c_mg", "Витамин C", "mg", "Витамины", 90.0, 75.0, upper = 2000.0),
        NutrientDefinition("vitamin_d_ug", "Витамин D", "ug", "Витамины", 15.0, 15.0, upper = 100.0),
        NutrientDefinition("vitamin_e_mg", "Витамин E, α-токоферол", "mg", "Витамины", 15.0, 15.0,
            note = "UL 1000 мг относится к добавленному α-токоферолу. Без отделения обогащённых продуктов автоматическая проверка неполна."),
        NutrientDefinition("vitamin_k_ug", "Витамин K", "ug", "Витамины", 120.0, 90.0, "AI"),
        NutrientDefinition("thiamin_mg", "B1 · тиамин", "mg", "Витамины", 1.2, 1.1),
        NutrientDefinition("riboflavin_mg", "B2 · рибофлавин", "mg", "Витамины", 1.3, 1.1),
        NutrientDefinition("niacin_mg", "B3 · ниацин", "mg", "Витамины", note = "Ниацин не равен ниациновым эквивалентам NE; норма 16/14 мг NE здесь автоматически не применяется."),
        NutrientDefinition("pantothenic_acid_mg", "B5 · пантотеновая кислота", "mg", "Витамины", 5.0, 5.0, "AI"),
        NutrientDefinition("vitamin_b6_mg", "Витамин B6", "mg", "Витамины", 1.3, 1.3,
            note = "Верхние пределы разных систем норм различаются; отсутствие предупреждения не означает безопасность высокой дозы."),
        NutrientDefinition("biotin_ug", "B7 · биотин", "ug", "Витамины", 30.0, 30.0, "AI"),
        NutrientDefinition("folate_dfe_ug", "B9 · фолат, DFE", "ug", "Витамины", 400.0, 400.0),
        NutrientDefinition("folate_total_ug", "Фолат, всего", "ug", "Витамины", note = "Не равен DFE. Эквиваленты без сведений о форме и усвоении не вычисляются."),
        NutrientDefinition("folic_acid_ug", "Фолиевая кислота", "ug", "Витамины", upper = 1000.0,
            note = "Предел для синтетической фолиевой кислоты в добавках и обогащённых продуктах; не для общего фолата или DFE."),
        NutrientDefinition("vitamin_b12_ug", "Витамин B12", "ug", "Витамины", 2.4, 2.4),
        NutrientDefinition("choline_mg", "Холин", "mg", "Витамины", 550.0, 425.0, "AI", upper = 3500.0),
        NutrientDefinition("calcium_mg", "Кальций", "mg", "Минералы", 1000.0, 1000.0, upper = 2500.0),
        NutrientDefinition("magnesium_mg", "Магний", "mg", "Минералы", 420.0, 320.0, upper = 350.0,
            upperScope = "supplement", note = "UL относится к магнию из БАД и лекарств, а не из обычной еды. Лекарства учитываются только если внесены в дневник."),
        NutrientDefinition("potassium_mg", "Калий", "mg", "Минералы", 3400.0, 2600.0, "AI", sourceUrl = POTASSIUM_URL),
        NutrientDefinition("sodium_mg", "Натрий", "mg", "Минералы", 1500.0, 1500.0, "AI",
            note = "2300 мг — ориентир CDRR NASEM 2019, не токсикологический UL.", sourceUrl = SODIUM_URL),
        NutrientDefinition("phosphorus_mg", "Фосфор", "mg", "Минералы", 700.0, 700.0, upper = 4000.0),
        NutrientDefinition("iron_mg", "Железо", "mg", "Минералы", 8.0, 18.0, upper = 45.0),
        NutrientDefinition("zinc_mg", "Цинк", "mg", "Минералы", 11.0, 8.0, upper = 40.0),
        NutrientDefinition("copper_mg", "Медь", "mg", "Минералы", 0.9, 0.9, upper = 10.0),
        NutrientDefinition("manganese_mg", "Марганец", "mg", "Минералы", 2.3, 1.8, "AI", upper = 11.0),
        NutrientDefinition("selenium_ug", "Селен", "ug", "Минералы", 55.0, 55.0,
            note = "Верхние пределы разных систем норм различаются; высокая доза не оценивается как безопасная автоматически."),
        NutrientDefinition("iodine_ug", "Йод", "ug", "Минералы", 150.0, 150.0, upper = 1100.0),
        NutrientDefinition("usda_1099", "Фторид", "ug", "Минералы", 4000.0, 3000.0, "AI", upper = 10000.0),
        NutrientDefinition("usda_1096", "Хром", "ug", "Минералы", 35.0, 25.0, "AI"),
        NutrientDefinition("usda_1102", "Молибден", "ug", "Минералы", 45.0, 45.0, upper = 2000.0)
    )
    private val byId = definitions.associateBy { it.id }
    private val order = definitions.mapIndexed { i, n -> n.id to i }.toMap()
    fun find(id: String) = byId[id]
    fun order(id: String) = order[id] ?: 10000
    fun target(id: String, profile: NutritionProfile): Double? = profile.nutrientTargets[id] ?: when (profile.referenceProfile) {
        "adult_male" -> find(id)?.male
        "adult_female" -> find(id)?.female
        else -> null
    }
    fun profileLabel(profile: String) = when (profile) {
        "adult_male" -> "Мужчины 31–50 лет · NAS"
        "adult_female" -> "Женщины 31–50 лет · NAS"
        else -> "Только мои цели"
    }
    fun unit(unit: String) = when (unit) { "kcal" -> "ккал"; "g" -> "г"; "mg" -> "мг"; "ug" -> "мкг"; "ml" -> "мл"; "unit" -> "шт."; else -> unit }

    /** An incomplete diary can prove an excess, but cannot prove an intake is safe. */
    fun limitNotice(total: NutrientTotal, profile: NutritionProfile): NutrientLimitNotice? {
        if (profile.referenceProfile == "none" || total.unitConflict) return null
        val d = find(total.id) ?: return null
        val upper = d.upper ?: return null
        val amount = if (d.upperScope == "supplement") total.supplementAmount else total.amount
        val scope = if (d.upperScope == "supplement") " из БАД" else ""
        return NutrientLimitNotice("UL NAS: ${format(upper)} ${unit(d.unit)}$scope" +
            if (amount != null && amount > upper) " · известное количество выше предела" else " · полнота состава влияет на сравнение",
            amount != null && amount > upper)
    }
    fun format(value: Double): String = java.text.DecimalFormat("0.##").format(value)
}
