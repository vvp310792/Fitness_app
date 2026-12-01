package com.fitnessapp.summary.plan

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class TrainingPlanRepositoryTest {
    private var signedIn: String? = UID_A
    private val kv = InMemoryPlanKeyValue()
    private val cache = PlanCacheStore(kv)
    private val remote = FakePlanRemote { signedIn }
    private val repo = TrainingPlanRepository(cache, remote, { signedIn }, { 500L })

    private fun state() = repo.view.value.state

    @Test fun createAndPushFirstRevision() = runBlocking {
        assertNull(repo.save(plan("a")))
        assertTrue(state().dirty)
        repo.sync()
        assertEquals(1L, remote.revision(UID_A))
        assertEquals(1L, state().baseRevision)
        assertFalse(state().dirty)
        assertEquals(500L, state().lastSyncedAtMillis)
    }

    @Test fun authIsolationBetweenAccounts() = runBlocking {
        repo.save(plan("a")); repo.sync()
        signedIn = UID_B
        repo.refresh()
        assertNull(state().plan)                       // кэш B пуст, план A не виден
        repo.sync()
        assertNull(state().plan)                       // и из облака B ничего не пришло
        assertNull(remote.docs[UID_B])
        assertEquals(PlanScope.Owner(UID_B), repo.view.value.scope)
        signedIn = UID_A
        repo.refresh()
        assertEquals(plan("a"), state().plan)
    }

    @Test fun fakeRemoteRefusesForeignOwner() = runBlocking {
        // Защита на стороне облака: запрос за чужого владельца отклоняется, как правилом Firestore.
        assertTrue(remote.read(UID_B) is RemoteRead.Failed)
        assertTrue(remote.compareAndSet(UID_B, 0L, plan("x")) is RemoteWrite.Failed)
        assertNull(remote.docs[UID_B])
    }

    @Test fun ownerSwitchMidSyncWritesToOriginalScope() = runBlocking {
        remote.put(UID_A, 3L, plan("cloud"))
        remote.duringRead = { signedIn = UID_B; remote.duringRead = null }
        repo.sync()
        assertEquals(plan("cloud"), cache.read(PlanScope.Owner(UID_A)).plan)
        assertNull(cache.read(PlanScope.Owner(UID_B)).plan)
        assertEquals(PlanScope.Owner(UID_B), repo.view.value.scope)
        assertNull(repo.view.value.message)           // итог чужого синка не показывается
    }

    @Test fun offlineKeepsEditDirtyWithError() = runBlocking {
        repo.save(plan("a"))
        remote.offline = true
        val msg = repo.sync()
        assertTrue(msg.startsWith("Нет связи"))
        assertTrue(state().dirty)
        assertEquals(plan("a"), state().plan)
        assertEquals(msg, state().lastError)
        remote.offline = false
        repo.sync()
        assertFalse(state().dirty)
        assertNull(state().lastError)
        assertEquals(1L, remote.revision(UID_A))
    }

    @Test fun offlineCacheSurvivesRestart() = runBlocking {
        repo.save(plan("a"))
        val again = TrainingPlanRepository(PlanCacheStore(kv), remote, { signedIn }, { 1L })
        assertEquals(plan("a"), again.view.value.state.plan)
        assertTrue(again.view.value.state.dirty)
    }

    @Test fun concurrentPcEditBecomesConflictThenKeepMine() = runBlocking {
        repo.save(plan("a")); repo.sync()             // ревизия 1
        repo.save(plan("phone"))
        remote.put(UID_A, 2L, plan("pc"))             // ПК записал свою правку
        repo.sync()
        assertEquals(plan("pc"), state().conflict?.plan)
        assertEquals(plan("phone"), state().plan)
        assertEquals(2L, remote.revision(UID_A))      // облако не тронуто
        assertTrue(repo.sync().startsWith("Есть конфликт"))
        repo.keepMine()
        repo.sync()
        assertEquals(3L, remote.revision(UID_A))
        assertNull(state().conflict)
        val cloud = TrainingPlanContract.fromFields(UID_A, remote.docs[UID_A]) as TrainingPlanContract.Read.Ok
        assertEquals(plan("phone"), cloud.remote.plan)
    }

    @Test fun conflictTakeTheirs() = runBlocking {
        repo.save(plan("a")); repo.sync()
        repo.save(plan("phone"))
        remote.put(UID_A, 2L, plan("pc"))
        repo.sync()
        repo.takeTheirs()
        assertEquals(plan("pc"), state().plan)
        assertFalse(state().dirty)
        assertEquals(2L, state().baseRevision)
        assertEquals(2L, remote.revision(UID_A))
    }

    @Test fun writeRaceDetectedByCompareAndSet() = runBlocking {
        repo.save(plan("a")); repo.sync()
        repo.save(plan("phone"))
        remote.beforeWrite = { remote.put(UID_A, 2L, plan("pc")) }
        repo.sync()
        assertEquals(plan("pc"), state().conflict?.plan)
        assertEquals(2L, remote.revision(UID_A))
    }

    @Test fun editDuringWriteStaysUnsent() = runBlocking {
        repo.save(plan("a"))
        remote.beforeWrite = { repo.save(plan("b")) }
        repo.sync()
        assertEquals(1L, remote.revision(UID_A))
        assertEquals(plan("b"), state().plan)
        assertTrue(state().dirty)
        assertEquals(1L, state().baseRevision)
        repo.sync()
        assertEquals(2L, remote.revision(UID_A))
        assertFalse(state().dirty)
    }

    @Test fun firstSyncWithExistingCloudPlanAsksUser() = runBlocking {
        remote.put(UID_A, 4L, plan("pc"))
        repo.save(plan("phone"))
        repo.sync()
        assertEquals(plan("pc"), state().conflict?.plan)
        assertEquals(4L, remote.revision(UID_A))
    }

    @Test fun cleanDeviceAdoptsCloudPlan() = runBlocking {
        remote.put(UID_A, 4L, plan("pc"))
        repo.sync()
        assertEquals(plan("pc"), state().plan)
        assertEquals(4L, state().baseRevision)
        assertEquals(0, remote.writes)
    }

    @Test fun rejectedCloudDocumentIsNotOverwritten() = runBlocking {
        remote.docs[UID_A] = TrainingPlanContract.toFields(UID_A, 2L, plan("x"), 1L, "pc") + (TrainingPlanContract.F_SHA to "bad")
        repo.save(plan("phone"))
        val msg = repo.sync()
        assertTrue(msg.startsWith("Облачный план не прошёл проверку"))
        assertEquals("bad", remote.docs[UID_A]!![TrainingPlanContract.F_SHA])
        assertEquals(0, remote.writes)
        assertTrue(state().dirty)
    }

    @Test fun signedOutSyncRefusedWithoutNetwork() = runBlocking {
        signedIn = null
        repo.refresh()
        repo.save(plan("l"))
        assertTrue(repo.sync().contains("войдите"))
        assertEquals(0, remote.reads)
        assertEquals(PlanScope.Local, repo.view.value.scope)
    }

    @Test fun noCloudConfigured() = runBlocking {
        val r = TrainingPlanRepository(cache, null, { UID_A }, { 1L })
        assertEquals("Облако не настроено в этой сборке", r.sync())
    }

    @Test fun invalidImportRejectedPreviousPlanKept() {
        repo.save(plan("a"))
        assertNotNull(repo.importJson("{\"schemaVersion\":1}"))
        assertNotNull(repo.importJson("not json"))
        assertNotNull(repo.importJson(null))
        assertEquals(plan("a"), state().plan)
    }

    @Test fun invalidEditorPlanRejected() {
        assertNotNull(repo.save(plan("a").copy(title = " ")))
        assertNull(state().plan)
    }

    @Test fun localPlanMovesIntoAccountOnlyByButton() = runBlocking {
        signedIn = null
        repo.refresh()
        repo.save(plan("l"))
        signedIn = UID_A
        repo.refresh()
        assertNull(state().plan)
        assertTrue(repo.view.value.localPlanWaiting)
        assertNull(repo.adoptLocalIntoAccount())
        assertEquals(plan("l"), state().plan)
        assertTrue(state().dirty)
        assertFalse(repo.view.value.localPlanWaiting)
        assertNull(cache.read(PlanScope.Local).plan)
        repo.sync()
        assertEquals(1L, remote.revision(UID_A))
    }

    @Test fun adoptWithoutAccountRefused() {
        signedIn = null
        repo.refresh()
        repo.save(plan("l"))
        assertNotNull(repo.adoptLocalIntoAccount())
        assertEquals(plan("l"), cache.read(PlanScope.Local).plan)
    }

    @Test fun automaticSyncOnSaveAndReconnectAndRemoteChange() = runBlocking {
        val job = launch { repo.runAutomaticSync(pollMillis = 30L) }
        try {
            remote.offline = true
            assertNull(repo.save(plan("offline")))
            withTimeout(3_000) { while (state().lastError == null) delay(5) }
            assertTrue(state().dirty)
            assertNull(remote.docs[UID_A])
            remote.offline = false
            withTimeout(3_000) { while (state().dirty || remote.revision(UID_A) != 1L) delay(5) }
            remote.put(UID_A, 2L, plan("pc"))
            withTimeout(3_000) { while (state().plan != plan("pc")) delay(5) }
            assertEquals(2L, state().baseRevision)
            assertEquals(1, remote.writes)
        } finally { job.cancelAndJoin() }
    }

    @Test fun automaticSyncStartsOnAccountSignInAndDoesNotCrossOwners() = runBlocking {
        signedIn = null
        repo.refresh()
        val job = launch { repo.runAutomaticSync(pollMillis = 30L) }
        try {
            repo.save(plan("unowned"))
            delay(100)
            assertEquals(0, remote.reads)
            remote.put(UID_A, 2L, plan("account"))
            signedIn = UID_A
            repo.refresh()
            withTimeout(3_000) { while (state().plan != plan("account")) delay(5) }
            assertEquals(plan("unowned"), cache.read(PlanScope.Local).plan)
            signedIn = UID_B
            repo.refresh()
            assertNull(state().plan)
            assertNotNull(repo.save(plan("old editor"), PlanScope.Owner(UID_A)))
            assertNotNull(repo.importJson(plan("old import").encode(), PlanScope.Owner(UID_A)))
            assertNull(cache.read(PlanScope.Owner(UID_B)).plan)
        } finally { job.cancelAndJoin() }
    }

    @Test fun staleEditorDoesNotOverwriteNewCloudRevision() = runBlocking {
        remote.put(UID_A, 1L, plan("before"))
        repo.sync()
        val editBase = state()
        remote.put(UID_A, 2L, plan("new from pc"))
        repo.sync()
        assertNotNull(repo.save(plan("old draft"), PlanScope.Owner(UID_A), editBase))
        assertNotNull(repo.importJson(plan("old file").encode(), PlanScope.Owner(UID_A), editBase))
        assertEquals(plan("new from pc"), state().plan)
        assertFalse(state().dirty)
        assertEquals(0, remote.writes)
    }

    @Test fun automaticSyncStopsAtConflictUntilExplicitChoice() = runBlocking {
        repo.save(plan("phone"))
        remote.put(UID_A, 1L, plan("pc"))
        val job = launch { repo.runAutomaticSync(pollMillis = 30L) }
        try {
            withTimeout(3_000) { while (state().conflict == null) delay(5) }
            val reads = remote.reads
            delay(100)
            assertEquals(reads, remote.reads)
            assertEquals(0, remote.writes)
            repo.keepMine()
            withTimeout(3_000) { while (state().dirty) delay(5) }
            assertEquals(2L, remote.revision(UID_A))
        } finally { job.cancelAndJoin() }
    }
}
