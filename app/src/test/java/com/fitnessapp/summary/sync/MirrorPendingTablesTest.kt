package com.fitnessapp.summary.sync

import org.junit.Assert.*
import org.junit.Test

class MirrorPendingTablesTest {
    @Test fun changesDuringSuccessfulUploadAreNotLost() {
        val q = MirrorPendingTables()
        q.add(listOf("scale_measurements"))
        val active = q.take()
        q.add(listOf("scale_measurements", "daily_summaries"))
        q.finish(active, true)
        assertEquals(setOf("scale_measurements", "daily_summaries"), q.take())
    }

    @Test fun failedUploadRequeuesWholeBatchAlongsideNewChanges() {
        val q = MirrorPendingTables()
        q.add(listOf("scale_measurements", "garmin_body_composition"))
        val active = q.take()
        q.add(listOf("daily_summaries"))
        q.finish(active, false)
        assertEquals(setOf("scale_measurements", "garmin_body_composition", "daily_summaries"), q.take())
    }

    @Test fun repeatedInvalidationsCoalesceAndSuccessfulBatchIsRemoved() {
        val q = MirrorPendingTables()
        repeat(100) { q.add(listOf("scale_measurements")) }
        val active = q.take()
        assertEquals(setOf("scale_measurements"), active)
        q.finish(active, true)
        assertTrue(q.isEmpty())
    }

    @Test fun accountStopClearsQueuedChanges() {
        val q = MirrorPendingTables()
        q.add(listOf("scale_measurements"))
        q.clear()
        assertTrue(q.isEmpty())
    }
}
