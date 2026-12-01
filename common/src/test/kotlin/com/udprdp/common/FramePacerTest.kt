package com.udprdp.common
import org.junit.Assert.*
import org.junit.Test
class FramePacerTest {
    @Test fun learnsFilmCadenceWithoutQueueGrowth() {
        val p=FramePacer(60,60f)
        repeat(100) { i ->
            val pts=1_000_000L+i*41_667L
            val now=pts*1000+12_000_000L+(i%3)*1_000_000L
            val target=p.target(now,pts,0,true)
            assertTrue(target in now..now+12_000_000L)
        }
        assertEquals(24f,p.estimatedFps,0.1f)
    }
    @Test fun lateFramesDoNotBuildAPlayoutQueue() {
        val p=FramePacer(60,60f)
        repeat(150) { i ->
            val pts=1_000_000L+i*41_667L
            val now=pts*1000+20_000_000L+if(i%15==0)35_000_000L else 0L
            val target=p.target(now,pts,now-2_000_000L,true)
            assertTrue(target in now..now+12_000_000L)
        }
    }
    @Test fun lateCaptureSkipsPhaseWaitWithoutLosingCadence(){
        val p=FramePacer(60,60f)
        repeat(30) { i ->
            val pts=1_000_000L+i*41_667L
            val now=pts*1000+60_000_000L
            assertEquals(now,p.target(now,pts,now-2_000_000L,true,late=true))
        }
        assertEquals(24f,p.estimatedFps,0.1f)
        val pts=1_000_000L+30*41_667L
        val now=pts*1000+30_000_000L
        assertTrue(p.target(now,pts,0,true) in now..now+12_000_000L)
    }
    @Test fun filmToGameQuicklyLeavesFilmBudget(){
        val p=FramePacer(60,60f)
        var pts=1_000_000L
        repeat(30) {
            pts+=41_667
            p.target(pts*1000+12_000_000L,pts,0,true)
        }
        assertEquals(24f,p.estimatedFps,0.1f)
        repeat(20) { i ->
            pts+=16_667
            val now=pts*1000+12_000_000L
            val target=p.target(now,pts,now-1_000_000L,true)
            if(i>=3)assertTrue(target in now..now+6_000_000L)
        }
        assertEquals(60f,p.estimatedFps,0.1f)
    }
    @Test fun gamesAndDiscontinuitiesStayBounded() {
        val p=FramePacer(60,60f)
        repeat(30) { i ->
            val pts=1_000_000L+i*16_667L
            val now=pts*1000+10_000_000L
            assertTrue(p.target(now,pts,0,true) in now..now+6_000_000L)
        }
        assertEquals(60f,p.estimatedFps,0.1f)
        assertTrue(p.target(5_000_000_000L,5_000_000L,0,true)<=5_006_000_000L)
        assertEquals(0f,p.estimatedFps,0.1f)
        assertEquals(6_000_000_000L,p.target(6_000_000_000L,6_000_000L,0,false))
    }
}
