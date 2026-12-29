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
        assertEquals(setOf("android", "com.example.one"), RogPowerControls.parseRestricted("android\ncom.example.one"))
        assertNull(RogPowerControls.parseRestricted("Security exception: denied"))
        assertNull(RogPowerControls.parseRestricted("com.example.one\npermission denied"))
    }

    @Test fun appModeReadbackDoesNotGuess() {
        assertEquals("ignore", RogPowerControls.parseMode("RUN_ANY_IN_BACKGROUND: ignore; time=+2s"))
        assertEquals("allow", RogPowerControls.parseMode("Uid mode: RUN_ANY_IN_BACKGROUND: allow"))
        assertEquals("default", RogPowerControls.parseMode("No operations."))
        assertEquals("Android's reply for an app without its own record", "default",
            RogPowerControls.parseMode("No operations.\nDefault mode: allow\n"))
        assertNull(RogPowerControls.parseMode("No operations.\nError: permission denied"))
        assertNull(RogPowerControls.parseMode("Default mode: allow"))
        assertNull(RogPowerControls.parseMode("RUN_ANY_IN_BACKGROUND: ignore\nUid mode: RUN_ANY_IN_BACKGROUND: allow"))
        assertNull(RogPowerControls.parseMode("Error: permission denied"))
        assertNull(RogPowerControls.parseMode("RUN_ANY_IN_BACKGROUND: ignore\nError: permission denied"))
    }

    @Test fun exactModeMappingRejectsPartialOrInconsistentStates() {
        assertEquals(RogNativeMode.DYNAMIC, RogNativeModeProfile.decode(9, 9, 0))
        assertEquals(RogNativeMode.X_MODE, RogNativeModeProfile.decode(5, 5, 1))
        assertEquals(RogNativeMode.ULTRA_DURABLE, RogNativeModeProfile.decode(11, 11, 0))
        assertNull(RogNativeModeProfile.decode(9, 5, 0))
        assertNull(RogNativeModeProfile.decode(5, 5, 0))
        assertNull(RogNativeModeProfile.decode(null, 9, 0))
        assertNull(RogNativeModeProfile.decode(7, 7, 0))
        assertTrue(RogNativeModeProfile.configured("saver,custom(com.asus.gamecenter/.tile.XModeTileService)"))
        assertTrue(RogNativeModeProfile.configured("custom(com.asus.gamecenter/com.asus.gamecenter.tile.XModeTileService)"))
        assertFalse(RogNativeModeProfile.configured("custom(com.fake/.XModeTileService)"))
        assertFalse(RogNativeModeProfile.mayToggle(null, true))
        assertFalse(RogNativeModeProfile.mayToggle(RogNativeMode.X_MODE, true))
        assertTrue(RogNativeModeProfile.mayToggle(RogNativeMode.DYNAMIC, true))
        assertTrue(RogNativeModeProfile.mayToggle(RogNativeMode.X_MODE, false))
        assertFalse(RogNativeModeProfile.confirmed(null, false))
        assertTrue(RogNativeModeProfile.confirmed(RogNativeMode.ULTRA_DURABLE, false))
    }

    @Test fun duplicateReadbacksAndMislabeledCapturesAreNotTrusted() {
        val readback = RogNativeModeProfile.parseReadback("global=9\nsystem=9\ngame=0\nglobal=5\ncharging=0")
        assertNull(readback["global"])
        assertNull(RogNativeModeProfile.decode(readback["global"]?.toIntOrNull(),
            readback["system"]?.toIntOrNull(), readback["game"]?.toIntOrNull()))
        val snapshot = mapOf("global:asus_sys_mode" to "11",
            "system:asus_power_saver_mode" to "11", "global:asus_gamemode" to "0")
        assertEquals(RogNativeMode.ULTRA_DURABLE, RogNativeModeProfile.decodeSnapshot(snapshot))
        assertNull(RogNativeModeProfile.decodeSnapshot(snapshot - "global:asus_gamemode"))
        assertNull(RogNativeModeProfile.decodeSnapshot(snapshot + ("system:asus_power_saver_mode" to "9")))
    }

    @Test fun packageNamesAreValidated() {
        assertTrue(RogPowerControls.packageName("com.example_app.Power"))
        assertFalse(RogPowerControls.packageName("com.example;id"))
        assertFalse(RogPowerControls.packageName("--user"))
    }
}
