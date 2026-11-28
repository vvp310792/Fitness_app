package com.fitnessapp.summary.ui.workouts

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkoutCardPresentationTest {
    @Test fun defaultTitlesDoNotRepeatSport() {
        assertEquals("Бег",workoutCardTitle("Бег","Бег"))
        assertEquals("Велосипед",workoutCardTitle("Велосипед"," велосипед "))
        assertEquals("Плавание",workoutCardTitle("Плавание",""))
    }
    @Test fun customTitlesArePreserved() {
        assertEquals("Вечерний бег",workoutCardTitle("Бег","Вечерний бег"))
        assertEquals("Интервалы 8 × 400",workoutCardTitle("Бег","Интервалы 8 × 400"))
    }
}
