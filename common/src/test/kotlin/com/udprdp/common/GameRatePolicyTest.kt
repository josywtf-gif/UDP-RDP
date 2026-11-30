package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class GameRatePolicyTest {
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
            assertTrue(due in t..(t+16_666_666L))
        }
        assertEquals(now,p.target(now,1000,now,false))
    }
}
