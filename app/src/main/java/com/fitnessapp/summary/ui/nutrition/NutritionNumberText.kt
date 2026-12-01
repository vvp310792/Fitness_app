package com.fitnessapp.summary.ui.nutrition

import java.math.BigDecimal

/** Display rounding is never used to initialise an editable saved value. */
internal fun inputNumber(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

internal fun inputPercent(fraction: Double): String =
    BigDecimal.valueOf(fraction).movePointRight(2).stripTrailingZeros().toPlainString()

internal fun percentToFraction(percent: String): Double =
    BigDecimal(percent.trim().replace(',', '.')).movePointLeft(2).toDouble()
