package com.fitnessapp.summary.plan

import org.junit.Assert.*
import org.junit.Test

class PlanSyncEngineTest {
    private fun remote(rev: Long, tag: String) = RemotePlan(rev, plan(tag), 0L, "pc")

    @Test fun nothingAnywhereIsNoop() {
        assertSame(PlanDecision.Noop, PlanSyncEngine.reconcile(LocalPlanState(), null))
    }

    @Test fun newLocalPlanPushesFirstRevision() {
        assertEquals(PlanDecision.Push(0L), PlanSyncEngine.reconcile(LocalPlanState(plan("a"), dirty = true), null))
    }

    @Test fun deletedRemoteIsRecreatedFromSyncedCopy() {
        assertEquals(PlanDecision.Push(0L), PlanSyncEngine.reconcile(LocalPlanState(plan("a"), baseRevision = 4), null))
    }

    @Test fun neverSyncedCleanLocalWithoutRemoteIsNoop() {
        assertSame(PlanDecision.Noop, PlanSyncEngine.reconcile(LocalPlanState(plan("a")), null))
    }

    @Test fun sameContentAdoptsRevisionOnly() {
        val r = remote(5, "a")
        assertEquals(PlanDecision.Adopt(r), PlanSyncEngine.reconcile(LocalPlanState(plan("a"), baseRevision = 2, dirty = true), r))
        assertSame(PlanDecision.Noop, PlanSyncEngine.reconcile(LocalPlanState(plan("a"), baseRevision = 5), r))
    }

    @Test fun cleanLocalTakesRemote() {
        val r = remote(5, "b")
        assertEquals(PlanDecision.Adopt(r), PlanSyncEngine.reconcile(LocalPlanState(plan("a"), baseRevision = 4), r))
        assertEquals(PlanDecision.Adopt(r), PlanSyncEngine.reconcile(LocalPlanState(), r))
    }

    @Test fun dirtyOnSameBasePushes() {
        assertEquals(PlanDecision.Push(4L), PlanSyncEngine.reconcile(LocalPlanState(plan("a"), baseRevision = 4, dirty = true), remote(4, "b")))
    }

    @Test fun dirtyOnStaleBaseIsConflict() {
        val r = remote(5, "b")
        assertEquals(PlanDecision.Conflict(r), PlanSyncEngine.reconcile(LocalPlanState(plan("a"), baseRevision = 4, dirty = true), r))
        // Первая синхронизация при уже существующем облачном плане — тоже выбор человека.
        assertEquals(PlanDecision.Conflict(r), PlanSyncEngine.reconcile(LocalPlanState(plan("a"), dirty = true), r))
    }

    @Test fun keepMineRebasesOntoRemote() {
        val s = PlanSyncEngine.keepMine(LocalPlanState(plan("a"), baseRevision = 4, dirty = true, conflict = remote(7, "b")))
        assertEquals(7L, s.baseRevision)
        assertTrue(s.dirty)
        assertNull(s.conflict)
        assertEquals(plan("a"), s.plan)
        assertEquals(PlanDecision.Push(7L), PlanSyncEngine.reconcile(s, remote(7, "b")))
    }

    @Test fun takeTheirsDropsLocalEdit() {
        val s = PlanSyncEngine.takeTheirs(LocalPlanState(plan("a"), baseRevision = 4, dirty = true, conflict = remote(7, "b")), 99L)
        assertEquals(plan("b"), s.plan)
        assertEquals(7L, s.baseRevision)
        assertFalse(s.dirty)
        assertNull(s.conflict)
        assertEquals(99L, s.lastSyncedAtMillis)
    }

    @Test fun resolveWithoutConflictChangesNothing() {
        val s = LocalPlanState(plan("a"), baseRevision = 2)
        assertSame(s, PlanSyncEngine.keepMine(s))
        assertSame(s, PlanSyncEngine.takeTheirs(s, 1L))
    }

    @Test fun editOfSamePlanIsNotDirty() {
        val s = LocalPlanState(plan("a"), baseRevision = 2)
        assertSame(s, PlanSyncEngine.edit(s, plan("a")))
        assertTrue(PlanSyncEngine.edit(s, plan("b")).dirty)
    }
}
