package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class SourceAgeGuardTest {
    @Test fun staleEpochAndHysteresis() {
        val g=SourceAgeGuard(60)
        assertEquals(SourceAgeGuard.Action.PASS,g.observe(20_000))
        repeat(3){assertEquals(SourceAgeGuard.Action.PASS,g.observe(150_000))}
        assertEquals(SourceAgeGuard.Action.RESET,g.observe(150_000))
        assertEquals(SourceAgeGuard.Action.DROP,g.observe(140_000))
        assertEquals(SourceAgeGuard.Action.DROP,g.observe(null))
        assertEquals(SourceAgeGuard.Action.DROP,g.observe(100_000))
        assertEquals(SourceAgeGuard.Action.RESUME,g.observe(40_000))
        assertFalse(g.waitingFresh)
        assertEquals(SourceAgeGuard.Action.PASS,g.observe(50_000))
    }
    @Test fun sourceRecoveryUsesWallClockAndShortCooldown() {
        val p=SourceRecoveryPolicy()
        assertFalse(p.shouldRestart(2599,100,600_000,null,1))
        assertTrue(p.shouldRestart(2600,100,600_000,null,1))
        assertFalse(p.shouldRestart(7000,3000,600_000,2600,3000))
        assertTrue(p.shouldRestart(10600,7000,600_000,2600,7000))
        assertFalse(p.shouldRestart(3000,0,600_000,null,1))
        assertFalse(p.shouldRestart(3599,100,150_000,null,1))
        assertTrue(p.shouldRestart(3600,100,150_000,null,1))
    }
    @Test fun keyCanResumeWithinHardLimitButNotWhenStale() {
        val g=SourceAgeGuard(60)
        assertEquals(SourceAgeGuard.Action.PASS,g.observe(600_000))
        assertEquals(SourceAgeGuard.Action.RESET,g.observe(600_000))
        assertEquals(SourceAgeGuard.Action.DROP,g.observe(250_000,true))
        assertEquals(SourceAgeGuard.Action.DROP,g.observe(100_000))
        assertEquals(SourceAgeGuard.Action.RESUME,g.observe(110_000,true))
    }
    @Test fun isolatedSpikesDoNotResetReferences() {
        val g=SourceAgeGuard(60)
        repeat(30){assertEquals(SourceAgeGuard.Action.PASS,g.observe(180_000));assertEquals(SourceAgeGuard.Action.PASS,g.observe(15_000))}
        assertFalse(g.waitingFresh)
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
