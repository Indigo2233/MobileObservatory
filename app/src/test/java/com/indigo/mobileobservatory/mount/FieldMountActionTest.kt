package com.indigo.mobileobservatory.mount

import com.indigo.mobileobservatory.pointing.MountModelRevision
import com.indigo.mobileobservatory.pointing.PointingMountCapabilities
import org.junit.Assert.*
import org.junit.Test

class FieldMountActionTest {
    private val revision = MountModelRevision(1, 2, 3, "EQ")
    private val readOnly = PointingMountCapabilities(readCoordinates = true)

    @Test fun aReadOnlyMountNeverGrantsMotionAndSyncRequiresInitializationOnThisConnection() {
        val goto = readOnly.copy(goto = true)
        val write = goto.copy(sync = true)
        for (action in FieldMountAction.entries) assertFalse(FieldMountRequest(action, revision, true).permitted(readOnly, revision))
        assertTrue(FieldMountRequest(FieldMountAction.OFFSET_CENTER, revision).permitted(goto, revision))
        assertTrue(FieldMountRequest(FieldMountAction.CHECK_POINTING, revision).permitted(goto, revision))
        val sync = FieldMountRequest(FieldMountAction.SYNC_CENTER, revision)
        assertFalse(sync.permitted(write, revision))
        assertFalse(sync.copy(initializationConfirmed = true).permitted(goto, revision))
        assertTrue(sync.copy(initializationConfirmed = true).permitted(write, revision))
        listOf(revision.copy(connection = 2), revision.copy(zero = 4), revision.copy(model = 4), revision.copy(mode = "AZ"))
            .forEach { assertFalse(sync.copy(initializationConfirmed = true).permitted(write, it)) }
    }

    @Test fun verifyRejectsAliasesAndBothIntendedAndActualSyncFieldsAcrossTheRaSeam() {
        val after = revision.copy(model = 3)
        val fields = FieldMountSyncFields.record(null, revision, after, "M45", MountCoordinates(23.99, 4.0), MountCoordinates(.4, 4.0))
        assertFalse(fields.independent(" M45 ", MountCoordinates(6.0, 4.0)))
        assertFalse(fields.independent("alias", MountCoordinates(.01, 4.0)))
        assertFalse(fields.independent("alias", MountCoordinates(.41, 4.0)))
        assertTrue(fields.independent("other", MountCoordinates(2.0, 4.0)))
        val more = FieldMountSyncFields.record(fields, after, after.copy(model = 4), "B", MountCoordinates(2.0, 4.0), MountCoordinates(2.1, 4.0))
        assertFalse(more.independent("alias", MountCoordinates(23.99, 4.0)))
        val externalRevision = after.copy(connection = 2)
        val fresh = FieldMountSyncFields.record(fields, externalRevision, externalRevision.copy(model = 4), "B",
            MountCoordinates(2.0, 4.0), MountCoordinates(2.1, 4.0))
        assertTrue(fresh.independent("M45", MountCoordinates(23.99, 4.0)))
    }
}
