package com.indigo.mobileobservatory.ui.screens

import org.junit.Assert.*
import org.junit.Test

class FieldGuideAvailabilityTest {
    private val phone = FieldGuideSource.PHONE
    private val main = FieldGuideSource.MAIN
    private val auxiliary = FieldGuideSource.AUXILIARY
    private val available = FieldGuideAvailability("main camera", null, "guide camera", null)

    @Test fun bestIdleMatchedPathIsOfferedWithoutOverridingAnExplicitChoice() {
        assertEquals(main, available.offer(phone, null))
        assertEquals(auxiliary, available.copy(mainIssue = "recording").offer(phone, null))
        assertNull(available.copy(mainIssue = "recording", auxiliaryIssue = "guiding").offer(phone, null))
        assertNull(available.offer(phone, phone))
        assertNull(available.offer(auxiliary, auxiliary))
    }

    @Test fun unplugAndReconnectRespectTheSelectedDevice() {
        val unplugged = available.copy(mainId = null)
        assertEquals(auxiliary, unplugged.recommended)
        assertNull(unplugged.offer(phone, main))
        assertEquals(main, available.offer(phone, main))
        assertEquals(auxiliary, available.offer(phone, auxiliary))
        assertNull(available.copy(auxiliaryIssue = "different optics").offer(phone, auxiliary))
    }
}
