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

    @Test fun severeBacklogCanRecoverEarlierButNotOnOneSpike() {
        val m=SourceAgeMonitor()
        val p=SourceRecoveryPolicy()
        for(t in 2000L..2900L step 100L) {
            m.observe(t,600_000L)
            assertEquals(t==2900L,p.shouldRestart(t,m.persistentSince(t),600_000L,null,1,m.severeSince(t)))
        }
        assertFalse(p.shouldRestart(2900,m.persistentSince(2900),600_000L,2000,1,m.severeSince(2900)))
        m.observe(3000,300_000L)
        assertEquals(0L,m.severeSince(3000))
        assertFalse(p.shouldRestart(3000,m.persistentSince(3000),300_000L,null,1))
        assertEquals(0L,m.persistentSince(3501))
    }

    @Test fun onlyContinuousHealthyPicturesRearmRecovery() {
        val m=SourceAgeMonitor()
        m.observe(100,30_000L);m.observe(200,40_000L)
        assertEquals(100L,m.healthySince(200))
        assertEquals(0L,m.healthySince(701))
        m.observe(800,30_000L);assertEquals(800L,m.healthySince(800))
        m.observe(900,150_000L);assertEquals(0L,m.healthySince(900))
        m.observe(1000,null);assertEquals(0L,m.healthySince(1000))
    }

    @Test fun sustainedIntermediateBacklogRecoversBeforeSevereAge() {
        val m=SourceAgeMonitor();val p=SourceRecoveryPolicy()
        for(t in 2000L..4500L step 100L) {
            m.observe(t,200_000L)
            assertEquals(t==4500L,p.shouldRestart(t,m.persistentSince(t),200_000L,null,1,m.severeSince(t)))
        }
        assertFalse(p.shouldRestart(4500,m.persistentSince(4500),200_000L,4000,1,m.severeSince(4500)))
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
