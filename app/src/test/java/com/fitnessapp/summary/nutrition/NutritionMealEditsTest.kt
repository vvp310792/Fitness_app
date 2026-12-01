package com.fitnessapp.summary.nutrition

import org.junit.Assert.*
import org.junit.Test

class NutritionMealEditsTest {
    private val owner = "firebase:cas-fixture"
    private val photo = NutritionPhoto(sha256 = "a".repeat(64))
    private val original = NutritionMeal(items = listOf(NutritionItem(name = "CAS fixture", quantity = 100.0)),
        photos = listOf(photo), localVersion = 4, localOwnerId = owner)
    private val record = NutritionRecord(owner, "meal", original.id, original.date, NutritionJson.meal(original).toString(),
        revision = 2, localGeneration = 7, dirty = false, editGeneration = 4)
    private val archived = original.copy(photos = listOf(photo.copy(archiveStatus = "archived", archivePath = "archive/verified.jpg")))

    @Test fun archiveDuringEditPreservesBothPortionAndVerifiedReceipt() {
        val archivedJson = NutritionJson.meal(archived).toString()
        val updated = record.copy(payloadJson = archivedJson, localGeneration = 8,
            editGeneration = NutritionMealEdits.nextGeneration(record, "meal", original.id, archivedJson))
        val draft = original.copy(text = "Edited draft", items = original.items.map { it.copy(quantity = 125.0) })
        NutritionEditGuard.requireCurrent(owner, draft, updated)
        val merged = NutritionMealEdits.mergeArchive(draft, archived)
        assertEquals("Edited draft", merged.text)
        assertEquals(125.0, merged.items.single().quantity, 0.0)
        assertEquals("archived", merged.photos.single().archiveStatus)
        assertEquals("archive/verified.jpg", merged.photos.single().archivePath)
        assertEquals(4L, updated.editGeneration)
        assertEquals(8L, updated.localGeneration)
    }

    @Test fun anArchiveReceiptCannotReattachAPhotoRemovedByTheUser() {
        assertTrue(NutritionMealEdits.mergeArchive(original.copy(photos = emptyList()), archived).photos.isEmpty())
    }

    @Test fun photoIdentityAndHashMustBothMatchBeforeMergingReceipt() {
        val replacement = photo.copy(sha256 = "b".repeat(64))
        val edited = original.copy(photos = listOf(replacement))
        assertEquals(replacement, NutritionMealEdits.mergeArchive(edited, archived).photos.single())
        val differentId = photo.copy(id = java.util.UUID.randomUUID().toString())
        assertEquals(differentId, NutritionMealEdits.mergeArchive(original.copy(photos = listOf(differentId)), archived).photos.single())
    }

    @Test fun aNewRecognitionCompositionStillInvalidatesTheEditor() {
        val changed = original.copy(items = original.items.map { it.copy(quantity = 300.0) }, recognitionState = "ready")
        val json = NutritionJson.meal(changed).toString()
        val updated = record.copy(payloadJson = json, localGeneration = 8,
            editGeneration = NutritionMealEdits.nextGeneration(record, "meal", original.id, json))
        assertEquals(5L, updated.editGeneration)
        val error = assertThrows(NutritionFailure::class.java) { NutritionEditGuard.requireCurrent(owner, original, updated) }
        assertEquals("local_changed", error.code)
    }

    @Test fun pullingOnlyArchiveMetadataPreservesTheSemanticVersion() {
        val remote = record.copy(payloadJson = NutritionJson.meal(archived).toString(), revision = 3)
        val merged = NutritionMerge.receive(record, remote, "wire snapshot")
        assertEquals(4L, merged.editGeneration)
        assertEquals(8L, merged.localGeneration)
        assertEquals(remote.payloadJson, merged.payloadJson)
    }

    @Test fun archiveInFlightAckDoesNotEraseReceiptOrChangeSemanticVersion() {
        val afterArchive = record.copy(payloadJson = NutritionJson.meal(archived).toString(), localGeneration = 8, dirty = true)
        val pending = NutritionMutation("receipt-fixture", owner, "meal", original.id, 2, 7, false, record.payloadJson)
        val result = NutritionMerge.acknowledge(afterArchive, pending, record.copy(revision = 3))
        assertTrue(result.dirty)
        assertEquals(afterArchive.payloadJson, result.payloadJson)
        assertEquals(4L, result.editGeneration)
        assertEquals(3L, result.revision)
    }

    @Test fun deletingAMealRemainsASemanticChange() {
        assertEquals(5L, NutritionMealEdits.nextGeneration(record, "meal", original.id, record.payloadJson, deleted = true))
    }
}
