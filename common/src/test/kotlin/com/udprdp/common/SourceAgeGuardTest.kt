package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class SourceAgeGuardTest {
    @Test fun staleEpochAndHysteresis() {
        val g=SourceAgeGuard(60)
        assertEquals(SourceAgeGuard.Action.PASS,g.observe(20_000))
        assertEquals(SourceAgeGuard.Action.RESET,g.observe(150_000))
        assertEquals(SourceAgeGuard.Action.DROP,g.observe(140_000))
        assertEquals(SourceAgeGuard.Action.DROP,g.observe(null))
        assertEquals(SourceAgeGuard.Action.DROP,g.observe(80_000))
        assertEquals(SourceAgeGuard.Action.RESUME,g.observe(40_000))
        assertFalse(g.waitingFresh)
        assertEquals(SourceAgeGuard.Action.PASS,g.observe(50_000))
    }
    @Test fun percentileWindowIncludesStaleFrames() {
        val w=SourceAgeWindow()
        repeat(100){w.add((it+1)*1000L,it>=95)}
        val s=w.snapshot()
        assertEquals(100,s.count)
        assertEquals(95_000L,s.p95Us!!)
        assertEquals(99_000L,s.p99Us!!)
        assertEquals(100_000L,s.maxUs!!)
        assertEquals(5,s.stale)
        assertNull(w.snapshot().maxUs)
    }
}
