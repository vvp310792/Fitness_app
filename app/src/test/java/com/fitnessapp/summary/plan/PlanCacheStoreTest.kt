package com.fitnessapp.summary.plan

import org.junit.Assert.*
import org.junit.Test

class PlanCacheStoreTest {
    private val kv = InMemoryPlanKeyValue()
    private val cache = PlanCacheStore(kv)

    @Test fun scopesAreIsolated() {
        cache.write(PlanScope.Owner(UID_A), LocalPlanState(plan("a"), baseRevision = 3))
        cache.write(PlanScope.Local, LocalPlanState(plan("l"), dirty = true))
        assertEquals(plan("a"), cache.read(PlanScope.Owner(UID_A)).plan)
        assertNull(cache.read(PlanScope.Owner(UID_B)).plan)
        assertEquals(plan("l"), cache.read(PlanScope.Local).plan)
    }

    @Test fun fullStateRoundTrip() {
        val s = LocalPlanState(plan("a"), 3, true, RemotePlan(4, plan("b"), 7L, "pc"), 9L, "ошибка")
        cache.write(PlanScope.Owner(UID_A), s)
        assertEquals(s, cache.read(PlanScope.Owner(UID_A)))
    }

    @Test fun defaultStateRemovesKey() {
        cache.write(PlanScope.Owner(UID_A), LocalPlanState(plan("a")))
        cache.write(PlanScope.Owner(UID_A), LocalPlanState())
        assertTrue(kv.keys().isEmpty())
    }

    @Test fun corruptEntryReadsAsEmpty() {
        kv.put("state:uid:$UID_A", "{broken")
        assertEquals(LocalPlanState(), cache.read(PlanScope.Owner(UID_A)))
    }

    @Test fun legacyMigratesOnlyIntoLocal() {
        assertTrue(cache.migrateLegacy(plan("old").encode()))
        assertEquals(plan("old"), cache.read(PlanScope.Local).plan)
        assertFalse(cache.read(PlanScope.Local).dirty)
        assertEquals(setOf("state:local"), kv.keys())
    }

    @Test fun legacyDoesNotOverwriteOrAcceptGarbage() {
        assertFalse(cache.migrateLegacy("not json"))
        assertFalse(cache.migrateLegacy(null))
        cache.write(PlanScope.Local, LocalPlanState(plan("new")))
        assertFalse(cache.migrateLegacy(plan("old").encode()))
        assertEquals(plan("new"), cache.read(PlanScope.Local).plan)
    }
}
