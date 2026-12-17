package com.aistra.hail.rog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RogPowerControlsTest {
    @Test fun restrictQueryIsStrictAndDoesNotTreatErrorsAsApps() {
        assertEquals(setOf("com.example.one", "com.example.two"),
            RogPowerControls.parseRestricted("com.example.one\ncom.example.two\n"))
        assertEquals(emptySet<String>(), RogPowerControls.parseRestricted("No operations."))
        assertNull(RogPowerControls.parseRestricted("Security exception: denied"))
        assertNull(RogPowerControls.parseRestricted("com.example.one\npermission denied"))
    }

    @Test fun appModeReadbackDoesNotGuess() {
        assertEquals("ignore", RogPowerControls.parseMode("RUN_ANY_IN_BACKGROUND: ignore; time=+2s"))
        assertEquals("allow", RogPowerControls.parseMode("Uid mode: RUN_ANY_IN_BACKGROUND: allow"))
        assertEquals("default", RogPowerControls.parseMode("No operations."))
        assertNull(RogPowerControls.parseMode("RUN_ANY_IN_BACKGROUND: ignore\nUid mode: RUN_ANY_IN_BACKGROUND: allow"))
        assertNull(RogPowerControls.parseMode("Error: permission denied"))
        assertNull(RogPowerControls.parseMode("RUN_ANY_IN_BACKGROUND: ignore\nError: permission denied"))
    }

    @Test fun packageNamesAreValidated() {
        assertTrue(RogPowerControls.packageName("com.example_app.Power"))
        assertFalse(RogPowerControls.packageName("com.example;id"))
        assertFalse(RogPowerControls.packageName("--user"))
    }
}
