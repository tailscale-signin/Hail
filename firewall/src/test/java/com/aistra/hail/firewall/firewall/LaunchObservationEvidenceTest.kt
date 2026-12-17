package com.aistra.hail.firewall.firewall

import org.junit.Assert.assertEquals
import org.junit.Test

class LaunchObservationEvidenceTest {
    private val key = "0:example.target"
    private val fence = LaunchObservationEvidence.Fence(10, 2, true)

    @Test fun preDispatchSameMillisecondEvidenceCannotConfirmTheNewLaunch() {
        val old = LaunchObservationEvidence.Sample(10, 2, key, 100, true)
        assertEquals(LaunchObservationEvidence.Result.NOT_OBSERVED,
            LaunchObservationEvidence.classify(key, fence, old))
        assertEquals(LaunchObservationEvidence.Result.FOREGROUND_OBSERVED,
            LaunchObservationEvidence.classify(key, fence, old.copy(sequence = 3)))
    }

    @Test fun anotherVisibleOrFocusedAppAndAnotherAndroidUserDoNotConfirmTarget() {
        for (observed in listOf(null, "0:example.other", "10:example.target")) {
            assertEquals(LaunchObservationEvidence.Result.NOT_OBSERVED,
                LaunchObservationEvidence.classify(key, fence,
                    LaunchObservationEvidence.Sample(10, 3, observed, 110, true)))
        }
    }

    @Test fun replacedSubscriptionCannotConfirmAnOlderDispatch() {
        assertEquals(LaunchObservationEvidence.Result.OBSERVER_REPLACED,
            LaunchObservationEvidence.classify(key, fence,
                LaunchObservationEvidence.Sample(11, 3, key, 110, true)))
    }

    @Test fun unobservedLaunchIsUnknownWhenObserverIsUnavailable() {
        val sample = LaunchObservationEvidence.Sample(10, 3, key, 110, true)
        assertEquals(LaunchObservationEvidence.Result.OBSERVER_UNAVAILABLE,
            LaunchObservationEvidence.classify(key, fence.copy(active = false), sample))
        assertEquals(LaunchObservationEvidence.Result.OBSERVER_UNAVAILABLE,
            LaunchObservationEvidence.classify(key, fence, sample.copy(active = false)))
    }
}
