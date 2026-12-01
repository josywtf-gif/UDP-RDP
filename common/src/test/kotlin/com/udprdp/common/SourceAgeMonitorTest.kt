package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class SourceAgeMonitorTest {
    @Test fun briefAgeSpikesDoNotRequestRestart() {
        val monitor=SourceAgeMonitor()
        val policy=SourceRecoveryPolicy()
        repeat(30) {
            val t=100L+it*100L
            monitor.observe(t,300_000L)
            assertFalse(policy.shouldRestart(t,monitor.persistentSince(t),300_000L,null,1))
            monitor.observe(t+50,30_000L)
            assertEquals(0L,monitor.persistentSince(t+50))
        }
    }

    @Test fun sustainedBacklogRequiresFreshEvidenceAndCooldown() {
        val monitor=SourceAgeMonitor()
        val policy=SourceRecoveryPolicy()
        for(t in 100L..2600L step 100L) {
            monitor.observe(t,600_000L)
            assertEquals(t==2600L,policy.shouldRestart(t,monitor.persistentSince(t),600_000L,null,1))
        }
        assertFalse(policy.shouldRestart(2600,monitor.persistentSince(2600),600_000L,2000,1))
        assertEquals(0L,monitor.persistentSince(3101))
        monitor.observe(3200,600_000L)
        assertEquals(3200L,monitor.persistentSince(3200))
        monitor.observe(3300,null)
        assertEquals(0L,monitor.persistentSince(3300))
    }

    @Test fun moderateAgeNeverEntersRecovery() {
        val monitor=SourceAgeMonitor()
        for(t in 100L..6000L step 100L)monitor.observe(t,150_000L)
        assertEquals(0L,monitor.persistentSince(6000))
        assertFalse(SourceRecoveryPolicy().shouldRestart(6000,100,150_000L,null,1))
    }

    @Test fun percentileWindowStillIncludesAllObservedFrames() {
        val w=SourceAgeWindow()
        repeat(100){w.add((it+1)*1000L,false)}
        val s=w.snapshot()
        assertEquals(100,s.count)
        assertEquals(95_000L,s.p95Us!!)
        assertEquals(99_000L,s.p99Us!!)
        assertEquals(100_000L,s.maxUs!!)
        assertEquals(0,s.stale)
        assertNull(w.snapshot().maxUs)
    }
}
