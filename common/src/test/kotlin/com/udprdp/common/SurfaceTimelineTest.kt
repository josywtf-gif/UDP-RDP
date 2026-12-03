package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class SurfaceTimelineTest {
    @Test fun immediateAndTimedPicturesUseOneLocalTimeline() {
        val p=SurfaceTimeline()
        val now=1_000_000_000L
        assertEquals(now,p.target(now,now))
        assertEquals(now+10_000_000L,p.target(now+6_000_000L,now+10_000_000L))
        assertEquals(now+10_000_001L,p.target(now+7_000_000L,now+7_000_000L))
        assertEquals(now+20_000_000L,p.target(now+20_000_000L,now+20_000_000L))
    }
    @Test fun thirtyFpsUsesOneBoundedTimelineAndDropsOnlyExcessPictures() {
        for(rate in listOf(30,31,32,35)) {
            val p=SurfaceTimeline()
            val start=1_000_000_000L
            var previous=Long.MIN_VALUE
            var shown=0
            repeat(rate*10){i->
                val now=start+i*1_000_000_000L/rate
                val target=p.target30(now,now,17_000_000L)
                if(target!=null) {
                    assertTrue(target in now..now+17_000_000L)
                    if(previous!=Long.MIN_VALUE)assertTrue(target-previous>=16_666_666L)
                    previous=target;shown++
                }
            }
            assertTrue("rate=$rate shown=$shown",shown in 299..300)
        }
    }
    @Test fun thirtyFpsDoesNotCatchUpOrReserveAnExtraSlot() {
        val p=SurfaceTimeline()
        val start=1_000_000_000L
        assertEquals(start,p.target30(start,start,0L))
        assertNull(p.target30(start+10_000_000L,start+10_000_000L,17_000_000L))
        assertEquals(start+33_333_334L,p.target30(start+25_000_000L,start+25_000_000L,17_000_000L))
        assertNull(p.target30(start+50_000_000L,start+50_000_000L,0L))
        assertEquals(start+100_000_000L,p.target30(start+100_000_000L,start+100_000_000L,0L))
        assertNull(p.target30(start+101_000_000L,start+101_000_000L,0L))
        p.reset()
        assertEquals(start+101_000_000L,p.target30(start+101_000_000L,start+101_000_000L,0L))
    }
    @Test fun exactThirtyFpsDoesNotDropForNanosecondRounding() {
        val p=SurfaceTimeline()
        repeat(900){i->
            val now=1_000_000_000L+i*1_000_000_000L/30
            val due=p.target30(now,now,17_000_000L)
            assertNotNull(due)
            assertTrue(due!! in now..now+17_000_000L)
        }
    }
    @Test fun zeroWaitAcceptsThirtyFpsWithMicrosecondRounding() {
        val p=SurfaceTimeline()
        repeat(900){i->
            val now=1_000_000_000L+(i*1_000_000L/30)*1000L
            assertEquals(now,p.target30(now,now,0L))
        }
    }
    @Test fun resetDiscardsOldGenerationReservation() {
        val p=SurfaceTimeline()
        p.target(100,200);p.reset()
        assertEquals(110L,p.target(110,90))
    }
}
