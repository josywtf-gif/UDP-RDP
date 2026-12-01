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
    @Test fun earlyFramesUseBoundedTimingAndLateFramesNeverWait() {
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
    @Test fun earlyPictureNeverExceedsBudgetOrHalfPeriod() {
        val p=InteractivePacer(60)
        repeat(10){i-> val pts=1_000_000L+i*16_667L;p.target(pts*1000+25_000_000L,pts,20_000_000L,false) }
        val pts=1_000_000L+10*16_667L;val now=pts*1000+10_000_000L
        assertEquals(now+8_000_000L,p.target(now,pts,20_000_000L,false))
        val next=pts+16_667L;val early=next*1000+10_000_000L
        assertEquals(early+3_000_000L,p.target(early,next,3_000_000L,false))
    }
    @Test fun isolatedLateFrameDoesNotShiftSourcePhase() {
        val p=InteractivePacer(60)
        repeat(10){i-> val pts=1_000_000L+i*16_667L;p.target(pts*1000+20_000_000L,pts,20_000_000L,false) }
        val pts=1_000_000L+10*16_667L
        val delayed=pts*1000+32_000_000L
        assertEquals(delayed,p.target(delayed,pts,20_000_000L,false))
        val next=pts+16_667
        val now=next*1000+20_000_000L
        assertEquals(now,p.target(now,next,20_000_000L,false))
    }
    @Test fun singleMissingSourceFrameKeepsPhase() {
        val p=InteractivePacer(60)
        repeat(10){i-> val pts=1_000_000L+i*16_667L;p.target(pts*1000+20_000_000L,pts,20_000_000L,false)}
        val pts=1_000_000L+11*16_667L
        val late=pts*1000+30_000_000L
        assertEquals(late,p.target(late,pts,20_000_000L,false))
        val next=pts+16_667L;val early=next*1000+15_000_000L
        assertEquals(early+5_000_000L,p.target(early,next,20_000_000L,false))
    }
    @Test fun fecPressureIsNormalizedWithinWindow(){
        assertFalse(FecPressurePolicy.alert(7,100))
        assertFalse(FecPressurePolicy.alert(8,1500))
        assertTrue(FecPressurePolicy.alert(12,1000))
        assertFalse(FecPressurePolicy.alert(100,0))
    }
}
