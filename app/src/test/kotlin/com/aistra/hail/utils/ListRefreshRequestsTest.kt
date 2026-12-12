package com.aistra.hail.utils

import org.junit.Assert.*
import org.junit.Test

class ListRefreshRequestsTest {
    @Test fun firewallBurstDuringResumeDoesNotRequestAnotherRoleOrMetadataLoad() {
        val requests = ListRefreshRequests()
        requests.request(metadata = true, roles = true, origin = "resume")
        val resume = requireNotNull(requests.take())
        assertTrue(resume.metadata)
        assertTrue(resume.roles)
        repeat(100) { requests.request(metadata = false, origin = "firewall_state") }
        assertTrue(requests.consumePresentation())
        assertNull(requests.take())
    }

    @Test fun packageInvalidationDuringResumeIsNotLostWithPresentationRefresh() {
        val requests = ListRefreshRequests()
        requests.request(metadata = true, roles = true, origin = "resume")
        requests.take()
        requests.request(metadata = true, origin = "metadata_invalidated")
        requests.request(metadata = false, origin = "firewall_state")
        assertFalse(requests.consumePresentation())
        val next = requireNotNull(requests.take())
        assertTrue(next.metadata)
        assertFalse(next.roles)
        assertEquals(setOf("metadata_invalidated", "firewall_state"), next.origins)
    }

    @Test fun forceRefreshArrivingDuringLoadSurvivesItsCompletion() {
        val requests = ListRefreshRequests()
        requests.request(metadata = true, origin = "resume")
        requests.take()
        requests.request(metadata = false, force = true, origin = "pull_refresh")
        assertFalse(requests.consumePresentation())
        val next = requireNotNull(requests.take())
        assertTrue(next.force)
        assertTrue(next.metadata)
    }

    @Test fun cancelledViewRestoresRequirementsWithoutDiscardingNewerRequest() {
        val requests = ListRefreshRequests()
        requests.request(metadata = true, roles = true, origin = "resume")
        val interrupted = requireNotNull(requests.take())
        requests.request(metadata = false, force = true, origin = "pull_refresh")
        requests.restore(interrupted)
        val next = requireNotNull(requests.take())
        assertTrue(next.force)
        assertTrue(next.roles)
        assertTrue(next.metadata)
        assertFalse(requests.hasPending)
    }
}
