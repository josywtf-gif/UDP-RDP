package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class GameRatePolicyTest {
    @Test fun safeStartAndRamp(){
        assertEquals(5_200_000,LinkBudget.initial(14_000_000,100_000,650,26,8))
        assertEquals(9_800_000,LinkBudget.initial(14_000_000,100_000,null,null,null))
        val p=GameRatePolicy(14_000_000,100_000,true,5_200_000)
        assertEquals(5_200_000,p.update(0,false,false))
        assertEquals(5_200_000,p.update(2000,false,false))
        assertTrue(p.update(4500,false,false)>5_200_000)
    }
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
    @Test fun idleTrafficCannotIncreaseRateButLossStillReduces() {
        val p=GameRatePolicy(12_000_000,100_000,true,8_000_000)
        repeat(20) { assertEquals(8_000_000,p.update(it*1000L,false,false,allowIncrease=false)) }
        assertTrue(p.update(21000,false,false,allowIncrease=true)>8_000_000)
        assertTrue(p.update(22000,true,false,true,allowIncrease=false)<8_000_000)
    }
    @Test fun repeatedConfirmedLossCutsRateAndDelaysRecovery(){
        val p=GameRatePolicy(12_000_000,100_000,true)
        assertEquals(12_000_000,p.update(0,false,false,confirmedLoss=true))
        val reduced=p.update(4000,false,false,confirmedLoss=true)
        assertEquals(10_200_000,reduced)
        assertEquals(reduced,p.update(8000,false,false))
        assertTrue(p.update(11000,false,false)>reduced)
    }
    @Test fun repeatedPressureReducesAndRecovers(){
        val p=GameRatePolicy(12_000_000,100_000,true)
        assertEquals(12_000_000,p.update(0,true,false))
        assertEquals(12_000_000,p.update(250,false,true))
        val reduced=p.update(500,true,false)
        assertTrue(reduced<12_000_000)
        assertEquals(reduced,p.update(1000,false,false))
        assertTrue(p.update(6000,false,false)>reduced)
    }
    @Test fun sustainedSevereRttLowersBitrateBelowNormalFloor() {
        val p=GameRatePolicy(12_000_000,100_000,true)
        repeat(20){p.update(it*750L,true,false,true)}
        assertEquals(3_000_000,p.update(15000,true,false,true))
        val fixed=GameRatePolicy(12_000_000,100_000,false)
        assertEquals(12_000_000,fixed.update(0,true,false,true))
    }
    @Test fun isolatedSevereEventCannotCutAgainOnCleanTick() {
        val p=GameRatePolicy(12_000_000,100_000,true)
        val reduced=p.update(0,true,false,true)
        assertEquals(9_000_000,reduced)
        assertEquals(reduced,p.update(750,false,false))
        assertEquals(reduced,p.update(1000,false,false))
        assertEquals(reduced,p.update(1500,false,false))
    }

    @Test fun staleOrdinaryPressureCannotTriggerDelayedCut() {
        val p=GameRatePolicy(12_000_000,100_000,true,10_000_000)
        p.update(0,true,false)
        p.update(250,true,false)
        p.update(500,true,false)
        assertEquals(10_000_000,p.update(1500,false,false))
        assertTrue(p.update(1750,true,false)<10_000_000)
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

    @Test fun fecAdapts(){
        val p=FecPolicy()
        assertEquals(3,p.update(0,false))
        assertEquals(2,p.update(10001,false))
        assertEquals(3,p.update(10002,true))
        assertEquals(2,p.update(20003,false))
    }
    @Test fun fixedModeAndFloor(){
        val fixed=GameRatePolicy(12_000_000,100_000,false)
        repeat(30){assertEquals(12_000_000,fixed.update(it*250L,true,true))}
        val adaptive=GameRatePolicy(12_000_000,8_000_000,true)
        repeat(60){assertTrue(adaptive.update(it*250L,true,true)>=8_000_000)}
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
