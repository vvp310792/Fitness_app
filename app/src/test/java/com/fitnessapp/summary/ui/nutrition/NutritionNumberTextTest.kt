package com.fitnessapp.summary.ui.nutrition

import org.junit.Assert.assertEquals
import org.junit.Test

class NutritionNumberTextTest {
    @Test fun openingAndSavingDecimalInputsDoesNotRoundStoredValues() {
        listOf(400.125, 100.00125, 0.00000001, 1.2345678901234567, 0.0, -12.345).forEach { value ->
            assertEquals(value, requiredNumber(inputNumber(value), allowNegative = true), 0.0)
        }
    }

    @Test fun displayedPercentRoundTripsTheOriginalCoefficientExactly() {
        listOf(0.0, 1.0, 0.8012345, 0.3333333333333333, 0.0000000123456).forEach { value ->
            assertEquals(value, percentToFraction(inputPercent(value)), 0.0)
        }
    }

    @Test fun userCanEnterAPercentWithTheRussianDecimalSeparator() {
        assertEquals(0.8012345, percentToFraction(" 80,12345 "), 0.0)
        assertEquals("80.12345", inputPercent(0.8012345))
    }
}
