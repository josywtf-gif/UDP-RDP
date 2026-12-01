package com.udprdp.common
import org.junit.Assert.*
import org.junit.Test

class InteractivePacerTest {
    @Test fun regularFramesHaveNoAddedDelay() {
        val p=InteractivePacer(60)
        repeat(100){i->val pts=1_000_000L+i*16_667L
            val now=pts*1000+15_000_000L
            assertEquals(now,p.target(now,pts,20_000_000L,false))}
    }
    @Test fun earlyFramesWaitAtMostFiveMillisecondsAndLateFramesNeverWait() {
        val p=InteractivePacer(60)
        repeat(10){i->val pts=1_000_000L+i*16_667L
            val now=pts*1000+20_000_000L
            p.target(now,pts,20_000_000L,false)}
        val pts=1_000_000L+10*16_667L
        val now=pts*1000+15_000_000L
        assertEquals(now+5_000_000L,p.target(now,pts,20_000_000L,false))
        val next=now+20_000_000L
        assertEquals(next,p.target(next,pts+16_667,20_000_000L,true))
        val idle=next+500_000_000L
        assertEquals(idle,p.target(idle,pts+500_000,20_000_000L,false))
    }
    @Test fun fecPressureIsNormalizedWithinWindow(){
        assertFalse(FecPressurePolicy.alert(7,100))
        assertFalse(FecPressurePolicy.alert(8,1500))
        assertTrue(FecPressurePolicy.alert(12,1000))
        assertFalse(FecPressurePolicy.alert(100,0))
    }
}
