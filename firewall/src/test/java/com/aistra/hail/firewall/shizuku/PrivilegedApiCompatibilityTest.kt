package com.aistra.hail.firewall.shizuku

import java.lang.reflect.InvocationTargetException
import org.junit.Assert.*
import org.junit.Test

class PrivilegedApiCompatibilityTest {
    @Test fun missingAndroidMethodIsClassifiedAcrossReflectionBoundary() {
        for (failure in listOf(NoSuchMethodError("changed method"), AbstractMethodError("new interface"),
            NoSuchMethodException("removed signature"), NoClassDefFoundError("removed type"))) {
            assertTrue(PrivilegedApiCompatibility.unavailable(InvocationTargetException(failure)))
            val classified = PrivilegedApiCompatibility.exception(failure)
            assertTrue(classified.message.orEmpty().contains("[UID_CAPABILITY_UNAVAILABLE]"))
            assertSame(failure, classified.cause)
        }
    }

    @Test fun permissionCancellationAndOrdinaryBugAreNotCompatibilityFailures() {
        for (failure in listOf(SecurityException("denied"), java.util.concurrent.CancellationException(),
            IllegalStateException("bad application state"), OutOfMemoryError())) {
            assertFalse(PrivilegedApiCompatibility.unavailable(InvocationTargetException(failure)))
        }
    }
}
