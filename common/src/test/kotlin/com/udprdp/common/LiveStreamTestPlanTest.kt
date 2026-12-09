package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class LiveStreamTestPlanTest {
    @Test fun durationAndProfiles() {
        assertEquals(1_200_000L,LiveStreamTestPlan.TOTAL_MS)
        for(i in 0 until LiveStreamTestPlan.STAGES) {
            assertEquals(i,LiveStreamTestPlan.stageAt(LiveStreamTestPlan.stageStartMs(i)))
            assertEquals(i,LiveStreamTestPlan.stageAt(LiveStreamTestPlan.stageStartMs(i+1)-1))
            val tcp=LiveStreamTestPlan.profile(i,10_000_000,false)
            assertEquals(0,tcp.normalMbps);assertEquals(0,tcp.largeMbps)
        }
        assertEquals(6,LiveStreamTestPlan.stageAt(1_200_000L))
        assertEquals(6,LiveStreamTestPlan.stageAt(Long.MAX_VALUE))
        assertEquals(0,LiveStreamTestPlan.stageAt(-1))
        val p=(0 until LiveStreamTestPlan.STAGES).map{LiveStreamTestPlan.profile(it,10_000_000,true)}
        assertEquals(listOf(0,40,0,40,0,0),p.map{it.normalMbps})
        assertEquals(listOf(0,0,80,80,0,0),p.map{it.largeMbps})
        assertEquals(listOf(0L,0L,0L,0L,5000L,0L),p.map{it.idrRequestMs})
        assertEquals(5000L,LiveStreamTestPlan.profile(4,10_000_000,false).idrRequestMs)
        for(rate in 2..50)for(i in 0 until LiveStreamTestPlan.STAGES){
            val q=LiveStreamTestPlan.profile(i,rate*1_000_000,true)
            assertTrue(q.normalMbps==0||q.normalMbps in 12..120)
            assertTrue(q.largeMbps==0||q.largeMbps in 12..120)
        }
    }
    @Test fun qualityDistinguishesCompletionAndFailures() {
        val q=LiveTestQuality()
        q.event("LocalQueueReset: startup")
        assertNull(q.summary(true,0,0))
        q.event("LIVE_TEST_BEGIN durationMs=1200000")
        repeat(1199){q.sample(60.0,60.0,0.0,60)}
        q.sample(20.0,30.0,0.0,60)
        assertTrue(q.summary(true,0,0)!!.contains("status=NO_FLAGS"))
        q.event("LocalQueueReset: key=false")
        q.event("UdpSendFailure: key=false")
        q.event("IDR request: local=true; networkLoss=false")
        q.sample(17.0,60.0,8.0,60)
        val result=q.summary(true,0,0)!!
        assertTrue(result.contains("status=FAIL"))
        assertTrue(result.contains("queueResets=1; sendFailures=1; localIdrRequests=1; senderDrops=8; severeSurfaceWindows=1"))
        assertTrue(q.summary(true,0,1)!!.contains("status=INCOMPLETE"))
    }
    @Test fun separateCategoriesAndReset() {
        val s=LiveTestFrameStats()
        s.record(false,false,1000,10,20,true)
        s.record(false,true,200000,30,40,false)
        s.record(true,false,300000,50,60,true)
        assertEquals("IDR=1/0/300000/50/60/300000; normal=1/0/1000/10/20/1000; large=1/1/200000/30/40/200000",s.drain())
        assertEquals("IDR=0/0/0/0/0/0; normal=0/0/0/0/0/0; large=0/0/0/0/0/0",s.drain())
    }
}
