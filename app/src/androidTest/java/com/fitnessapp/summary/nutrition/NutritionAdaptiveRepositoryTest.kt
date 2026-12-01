package com.fitnessapp.summary.nutrition

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Every fixture lives in a disposable database. No HTTP or production diary is involved. */
internal class AdaptiveTestStore : AutoCloseable {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "nutrition-adaptive-${UUID.randomUUID()}.db"
    val database = Room.databaseBuilder(context, NutritionDatabase::class.java, name)
        .addMigrations(NutritionDatabase.MIGRATION_1_2).build()
    val today: LocalDate = LocalDate.now()
    val reads = AtomicInteger(0)
    lateinit var fitness: NutritionAdaptiveFitness
    var readFitness: suspend (String, LocalDate) -> NutritionAdaptiveFitness = { _, _ -> fitness }
    val repository = NutritionRepository(context, database) { owner, day ->
        reads.incrementAndGet(); readFitness(owner, day)
    }
    val owner = repository.owner.value
    val policy = NutritionAdaptivePolicy(true, -0.1, 0.1, 100.0, -500.0, 500.0, 7)
    init {
        check(owner == NutritionRepository.LOCAL_OWNER) { "Adaptive fixture requires an unsigned-in CI emulator" }
        val start = today.minusDays(28).toEpochDay()
        fitness = NutritionAdaptiveFitness(owner,
            (0..27).map { NutritionEnergyObservation(start + it, 2000.0) },
            listOf(0, 1, 2).map { NutritionWeightObservation(start + it, 100.0, "Fixture scale") } +
                listOf(21, 22, 23).map { NutritionWeightObservation(start + it, 103.0, "Fixture scale") },
            listOf(NutritionTrainingObservation("fixture-early", start + 2, "RUNNING", 3600.0, false),
                NutritionTrainingObservation("fixture-late", start + 23, "RUNNING", 3600.0, false)), true)
    }
    suspend fun seed(): NutritionProfile {
        database.withTransaction {
            for (offset in 1..28) {
                val date = today.minusDays(offset.toLong()).toString()
                val meal = NutritionMeal(date = date, title = "TEST_ONLY_ADAPTIVE_FIXTURE", status = "confirmed", items = listOf(
                    NutritionItem(name = "TEST_ONLY_ENERGY_FIXTURE", quantity = 100.0, nutrients = listOf(
                        NutrientValue("energy_kcal", "Fixture energy", "kcal", 2000.0, "arithmetic fixture")))))
                database.dao().putRecord(NutritionRecord(owner, "meal", meal.id, date, NutritionJson.meal(meal).toString(), dirty = false))
                database.dao().putRecord(NutritionRecord(owner, "day", date, date, NutritionJson.day(NutritionDay(date, true)).toString(), dirty = false))
            }
        }
        return repository.saveProfile(repository.getProfile().copy(adaptivePolicy = policy,
            proteinG = 120.0, fatG = 80.0, carbohydrateG = 200.0, fiberG = 30.0))
    }
    suspend fun days(): List<NutritionDayTotal> = NutritionAnalytics.days(repository.observeMeals().first(), repository.observeDays().first())
    suspend fun proposal(): NutritionAdaptiveProposal = requireNotNull(NutritionAdaptive.evaluate(repository.getProfile(), days(), fitness,
        repository.observeTargetDecisions().first(), today, true).proposal)
    override fun close() { database.close(); context.deleteDatabase(name) }
}

@RunWith(AndroidJUnit4::class)
class NutritionAdaptiveRepositoryTest {
    @Test fun acceptingStepAtomicallyPreservesManualMacrosAndIndependentAudit() = runBlocking {
        AdaptiveTestStore().use { store ->
            val repo = store.repository
            val before = store.seed()
            val proposal = store.proposal()
            val audit = repo.applyAdaptiveProposal(proposal, proposal.decision.inputFingerprint)
            val after = repo.getProfile()
            assertEquals(before.copy(energyAdjustmentKcal = -100.0, localVersion = before.localVersion + 1), after)
            assertTrue(audit.createdAtMillis > 0)
            assertEquals(proposal.decision.copy(createdAtMillis = audit.createdAtMillis), audit)
            assertEquals(listOf(audit), repo.observeTargetDecisions().first())
            val changedRows = store.database.dao().records(store.owner).filter { it.dirty }
            assertEquals(setOf("profile", "target_decision"), changedRows.map { it.kind }.toSet())
            val rawAudit = requireNotNull(store.database.dao().record(store.owner, "target_decision", audit.id)).payloadJson
            assertFalse(rawAudit.contains("localOwnerId"))
            assertFalse(rawAudit.contains("localVersion"))
            assertEquals(1, store.reads.get())
            // Disabling or changing today's rule cannot rewrite its already confirmed historical basis.
            repo.saveProfile(after.copy(adaptivePolicy = NutritionAdaptivePolicy(), energyKcal = 1800.0))
            assertEquals(listOf(audit), repo.observeTargetDecisions().first())
            assertEquals(rawAudit, store.database.dao().record(store.owner, "target_decision", audit.id)?.payloadJson)
        }
    }

    @Test fun concurrentConfirmationsApplyExactlyOneStepAndOneAudit() = runBlocking {
        AdaptiveTestStore().use { store ->
            val before = store.seed()
            val proposal = store.proposal()
            val bothReading = CompletableDeferred<Unit>()
            val readers = AtomicInteger(0)
            store.readFitness = { _, _ ->
                if (readers.incrementAndGet() == 2) bothReading.complete(Unit)
                bothReading.await(); store.fitness
            }
            val outcomes = withTimeout(15000) { coroutineScope {
                val first = async(Dispatchers.IO) { runCatching { store.repository.applyAdaptiveProposal(proposal, proposal.decision.inputFingerprint) } }
                val second = async(Dispatchers.IO) { runCatching { store.repository.applyAdaptiveProposal(proposal, proposal.decision.inputFingerprint) } }
                listOf(first.await(), second.await())
            } }
            assertEquals(1, outcomes.count { it.isSuccess })
            assertTrue(outcomes.single { it.isFailure }.exceptionOrNull() is NutritionFailure)
            assertEquals(-100.0, store.repository.getProfile().energyAdjustmentKcal, 0.0)
            assertEquals(before.localVersion + 1, store.repository.getProfile().localVersion)
            assertEquals(1, store.repository.observeTargetDecisions().first().size)
        }
    }

    @Test fun profileChangedDuringFreshReadRejectsTheStaleReviewWithoutAnyAudit() = runBlocking {
        AdaptiveTestStore().use { store ->
            val before = store.seed()
            val proposal = store.proposal()
            val reading = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            store.readFitness = { _, _ -> reading.complete(Unit); release.await(); store.fitness }
            withTimeout(15000) { coroutineScope {
                val pending = async(Dispatchers.IO) { runCatching { store.repository.applyAdaptiveProposal(proposal, proposal.decision.inputFingerprint) } }
                try {
                    reading.await()
                    val latest = store.repository.saveProfile(before.copy(proteinG = 125.0))
                    release.complete(Unit)
                    val failure = pending.await().exceptionOrNull()
                    assertEquals("local_changed", (failure as NutritionFailure).code)
                    assertEquals(latest, store.repository.getProfile())
                    assertTrue(store.repository.observeTargetDecisions().first().isEmpty())
                } finally { release.complete(Unit) }
            } }
        }
    }

    @Test fun changedFitnessOrIncompleteFoodCannotReuseTrainingConsent() = runBlocking {
        AdaptiveTestStore().use { store ->
            val before = store.seed()
            val proposal = store.proposal()
            val originalFitness = store.fitness
            store.fitness = originalFitness.copy(training = originalFitness.training.mapIndexed { i, t ->
                if (i == 0) t.copy(seconds = 3700.0) else t
            })
            val fitnessFailure = runCatching { store.repository.applyAdaptiveProposal(proposal, proposal.decision.inputFingerprint) }.exceptionOrNull()
            assertEquals("review_changed", (fitnessFailure as NutritionFailure).code)
            store.fitness = originalFitness
            store.repository.setDayComplete(store.today.minusDays(1).toString(), false)
            val foodFailure = runCatching { store.repository.applyAdaptiveProposal(proposal, proposal.decision.inputFingerprint) }.exceptionOrNull()
            assertEquals("adaptation_unavailable", (foodFailure as NutritionFailure).code)
            assertEquals(before, store.repository.getProfile())
            assertTrue(store.repository.observeTargetDecisions().first().isEmpty())
            val consentFailure = runCatching { store.repository.applyAdaptiveProposal(proposal, "b".repeat(64)) }.exceptionOrNull()
            assertEquals("review_changed", (consentFailure as NutritionFailure).code)
        }
    }

    @Test fun previousOwnerReviewAndUnboundProfileCannotUseCurrentDefaultId() = runBlocking {
        AdaptiveTestStore().use { store ->
            val current = store.seed()
            val proposal = store.proposal()
            val previousOwner = "firebase:previous-adaptive-fixture"
            val previousProfile = current.copy(localOwnerId = previousOwner)
            val dao = store.database.dao()
            dao.putRecord(NutritionRecord(previousOwner, "profile", "default", payloadJson = NutritionJson.profile(previousProfile).toString(),
                editGeneration = previousProfile.localVersion))
            val currentRows = dao.records(store.owner)
            val previousRows = dao.records(previousOwner)
            val wrongOwner = proposal.copy(ownerId = previousOwner, profileSnapshot = previousProfile)
            val failure = runCatching { store.repository.applyAdaptiveProposal(wrongOwner, wrongOwner.decision.inputFingerprint) }.exceptionOrNull()
            assertEquals("owner_changed", (failure as NutritionFailure).code)
            val unbound = runCatching { store.repository.saveProfile(current.copy(localOwnerId = null)) }.exceptionOrNull()
            assertEquals("owner_changed", (unbound as NutritionFailure).code)
            assertEquals(0, store.reads.get())
            assertEquals(currentRows, dao.records(store.owner))
            assertEquals(previousRows, dao.records(previousOwner))
            assertTrue(store.repository.observeTargetDecisions().first().isEmpty())
        }
    }
}
