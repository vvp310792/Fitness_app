package com.fitnessapp.summary.scale

import com.fitnessapp.summary.data.ScaleMeasurement
import org.junit.Assert.*
import org.junit.Test

class ScaleMergeTest {
    private fun row(t: Long, weight: Int=80000, source: String=ScaleMeasurement.SOURCE_HEALTH_CONNECT,
                    fat: Float=0f, uploaded: Long=0L) =
        ScaleMeasurement(t, 20000L, weight, bodyFatPercent=fat, source=source,
            garminUploadedAtMillis=uploaded, updatedAtMillis=0L)
    private val window = 180000L

    @Test fun differentWeightsNearEachOtherAreRetained() {
        val p=planScaleMerge(listOf(row(1000L)),listOf(row(2000L,81000,ScaleMeasurement.SOURCE_ZEPP)),window)
        assertEquals(1,p.added)
        assertEquals(81000,p.upserts.single().weightGrams)
    }

    @Test fun sameWeightAcrossSourcesNearEachOtherDoesNotDuplicate() {
        val p=planScaleMerge(listOf(row(1000L)),listOf(row(2000L,source=ScaleMeasurement.SOURCE_ZEPP)),window)
        assertEquals(0,p.added)
        assertEquals(1,p.duplicates)
        assertTrue(p.upserts.isEmpty())
    }

    @Test fun exactConflictDoesNotEraseStoredWeight() {
        val p=planScaleMerge(listOf(row(1000L)),listOf(row(1000L,81000,ScaleMeasurement.SOURCE_ZEPP)),window)
        assertEquals(1,p.conflicts)
        assertTrue(p.upserts.isEmpty())
    }

    @Test fun primaryExactDuplicatePreservesUploadStampAndComposition() {
        val old=row(1000L,source=ScaleMeasurement.SOURCE_ZEPP,fat=23f,uploaded=999L)
        val p=planScaleMerge(listOf(old),listOf(row(1000L)),window)
        assertEquals(0,p.added)
        assertTrue(p.upserts.isEmpty())
        val enriched=planScaleMerge(listOf(row(1000L,uploaded=999L)),listOf(old),window)
        assertEquals(0,enriched.added)
        assertEquals(999L,enriched.upserts.single().garminUploadedAtMillis)
        assertEquals(23f,enriched.upserts.single().bodyFatPercent,0.01f)
    }

    @Test fun duplicateInputsWithinOneReadAreNotCountedTwice() {
        val r=row(1000L)
        val p=planScaleMerge(emptyList(),listOf(r,r),window)
        assertEquals(1,p.added)
        assertEquals(1,p.upserts.size)
    }

    @Test fun emptyWindowIsNotFreshData() {
        assertTrue(weightReadNote("Zepp",null,1700000000000L).contains("измерений нет"))
        assertTrue(weightReadNote("Zepp",null,null).contains("измерений нет"))
    }
}
