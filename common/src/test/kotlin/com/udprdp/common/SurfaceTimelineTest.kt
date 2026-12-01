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
    @Test fun resetDiscardsOldGenerationReservation() {
        val p=SurfaceTimeline()
        p.target(100,200);p.reset()
        assertEquals(110L,p.target(110,90))
    }
}
