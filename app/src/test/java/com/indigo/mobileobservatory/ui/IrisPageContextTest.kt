package com.indigo.mobileobservatory.ui

import com.indigo.mobileobservatory.ui.screens.IrisPageContext
import org.junit.Assert.assertEquals
import org.junit.Test

class IrisPageContextTest {
    @Test fun samplesOnlyTheFrontmostStepAndReleasesDisposedScreens() {
        val page = IrisPageContext()
        var backgroundReads = 0
        val removePage = page.register(0) { backgroundReads++; "guiding" }
        var quickStep = 1
        val removeAlignment = page.register(1) { "quick step $quickStep" }
        quickStep = 2
        assertEquals(0, backgroundReads)
        assertEquals("quick step 2", page.snapshot())
        assertEquals(0, backgroundReads)
        removeAlignment()
        assertEquals("guiding", page.snapshot())
        removePage()
        assertEquals("", page.snapshot())
        assertEquals(1, backgroundReads)
    }
}
