package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class CoreStabilityTest {
    @Test fun decoderRetryDoesNotRefreshControlDeadline() {
        val w=RecoveryWatch();w.reset(100);w.heartbeat(100,1,100,false)
        w.retryPlayback(10000)
        assertTrue(w.status(15100,0).expired)
    }
    @Test fun generationChangeDoesNotRefreshControlDeadline() {
        val w=RecoveryWatch();w.reset(100);w.heartbeat(100,1,100,false)
        w.nextGeneration(10000)
        assertTrue(w.status(15100,0).expired)
    }
    @Test fun successiveSurfaceTargetsAreStrictlyIncreasing() {
        val timeline=SurfaceTimeline()
        assertEquals(110L,timeline.target(100,110))
        assertEquals(111L,timeline.target(101,101))
        assertEquals(112L,timeline.target(102,102))
        timeline.reset()
        assertEquals(103L,timeline.target(103,103))
    }
}
