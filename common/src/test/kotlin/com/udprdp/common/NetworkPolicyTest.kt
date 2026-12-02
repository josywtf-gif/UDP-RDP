package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class NetworkPolicyTest {
    @Test fun linkUsesBurstEvidenceAndHold(){
        val l=AdaptiveLink()
        assertFalse(l.observe(0,8000))
        assertFalse(l.observe(100,100000))
        assertFalse(l.smooth(100))
        assertFalse(l.observe(150,90000))
        assertTrue(l.observe(200,85000))
        assertTrue(l.smooth(1000))
        assertFalse(l.smooth(3300))
        l.loss(3400);assertTrue(l.smooth(4000))
    }

    @Test fun cleanProbeAfterBurstIsNotAnotherCongestionVote() {
        val link=AdaptiveLink()
        repeat(12){link.observe(it*40L,8000)}
        link.observe(500,110000)
        link.observe(540,115000)
        assertTrue(link.observe(580,120000))
        assertTrue(link.severe(580))
        assertFalse(link.observe(900,8000))
        assertFalse(link.observe(1000,8000))
    }

    @Test fun bitrateFallsQuicklyAndRecoversSlowlyWithoutChangingEightMbps(){
        val l=AdaptiveLink()
        assertEquals(8_000_000,l.targetBitrate(0,8_000_000,8_000_000,8_000_000,12,100000,50000,true,true))
        assertEquals(12_000_000,l.targetBitrate(100,12_000_000,12_000_000,8_000_000,26,45000,0,false,false))
        assertEquals(10_000_000,l.targetBitrate(350,12_000_000,12_000_000,8_000_000,26,45000,12000,false,false))
        assertEquals(8_000_000,l.targetBitrate(600,10_000_000,12_000_000,8_000_000,26,0,0,true,false))
        assertTrue(l.bitratePressure(601))
        var rate=8_000_000
        for(now in 1000L..9000L step 100){
            l.observe(now,4000)
            rate=l.targetBitrate(now,rate,12_000_000,8_000_000,54,5000,0,false,false)
        }
        assertEquals(8_000_000,rate)
        for(now in 9100L..11000L step 100){
            l.observe(now,4000)
            rate=l.targetBitrate(now,rate,12_000_000,8_000_000,54,5000,0,false,false)
        }
        assertEquals(8_500_000,rate)
        assertEquals(12_000_000,AdaptiveLink().targetBitrate(1,16_000_000,16_000_000,12_000_000,26,50000,25000,true,false))
    }
    @Test fun rttAndLowRxRequireFreshCorroboration(){
        val l=AdaptiveLink()
        repeat(12){l.observe(it*40L,4000)}
        assertEquals(12_000_000,l.targetBitrate(450,12_000_000,12_000_000,8_000_000,26,0,0,false,false))
        l.observe(500,50000);l.observe(550,55000);l.observe(750,60000)
        assertEquals(10_000_000,l.targetBitrate(750,12_000_000,12_000_000,8_000_000,26,0,0,false,false))
        assertEquals(10_000_000,l.targetBitrate(1500,10_000_000,12_000_000,8_000_000,26,0,0,false,false))
    }
    @Test fun fecAdapts(){
        val p=FecPolicy()
        assertEquals(3,p.update(0,false))
        assertEquals(2,p.update(10001,false))
        assertEquals(3,p.update(10002,true))
        assertEquals(2,p.update(20003,false))
    }

    @Test fun pacingNeverSchedulesOverOneFrame(){
        val p=FramePacer(60,60f)
        val now=1_000_000_000L
        repeat(50){i->
            val t=now+i*12_000_000L
            val due=p.target(t,1_000_000+i*16_667L,t-2_000_000L,true)
            assertTrue(due in t..(t+17_000_000L))
        }
        assertEquals(now,p.target(now,1000,now,false))
    }
}
