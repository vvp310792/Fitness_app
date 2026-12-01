package com.fitnessapp.summary.nutrition

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NutritionMergeTest {
    private val complete = JSONObject().put("date", "2026-12-01").put("complete", true).toString()
    private val incomplete = JSONObject().put("date", "2026-12-01").put("complete", false).toString()
    private fun record(json: String = complete, revision: Long = 1, generation: Long = 1, dirty: Boolean = true) =
        NutritionRecord("owner", "day", "2026-12-01", "2026-12-01", json, revision, generation, dirty, editGeneration = generation)
    private fun mutation() = NutritionMutation("mutation", "owner", "day", "2026-12-01", 1, 1, false, complete)

    @Test fun acknowledgementCannotEraseAnEditMadeDuringRequest() {
        val editedWhileSending = record(incomplete, generation = 2)
        val reply = record(complete, revision = 2, dirty = false)
        val result = NutritionMerge.acknowledge(editedWhileSending, mutation(), reply)
        assertEquals(incomplete, result.payloadJson)
        assertEquals(2L, result.revision)
        assertEquals(2L, result.localGeneration)
        assertTrue(result.dirty)
    }

    @Test fun matchingAcknowledgementClearsOnlySentGeneration() {
        val result = NutritionMerge.acknowledge(record(), mutation(), record(revision = 2, dirty = false))
        assertFalse(result.dirty)
        assertEquals(2L, result.revision)
        assertEquals(complete, result.payloadJson)
    }

    @Test fun pullingANewerServerChangePreservesDirtyLocalAndExposesConflict() {
        val local = record(incomplete)
        val remote = record(complete, revision = 2, dirty = false)
        val result = NutritionMerge.receive(local, remote, "remote snapshot")
        assertEquals(incomplete, result.payloadJson)
        assertTrue(result.dirty)
        assertEquals("remote snapshot", result.conflictJson)
    }

    @Test fun pullingTheAcknowledgedRevisionIsIdempotent() {
        val newerEdit = record(incomplete, revision = 2, generation = 2)
        val remote = record(complete, revision = 2, dirty = false)
        assertEquals(newerEdit, NutritionMerge.receive(newerEdit, remote, "ignored"))
    }

    @Test fun serverTombstoneDoesNotDestroyUnsyncedEdit() {
        val local = record()
        val remote = record(revision = 2, dirty = false).copy(deleted = true)
        val result = NutritionMerge.receive(local, remote, "server tombstone")
        assertFalse(result.deleted)
        assertEquals("server tombstone", result.conflictJson)
    }

    @Test fun acknowledgementFromAnotherOwnerIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            NutritionMerge.acknowledge(record(), mutation(), record(revision = 2, dirty = false).copy(ownerId = "other"))
        }
    }
}
