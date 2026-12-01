package com.udprdp.common
import org.junit.Assert.*
import org.junit.Test
class FramePacerTest {
    @Test fun cachedStatisticsResetOnDiscontinuity(){
        val p=FramePacer(60,60f)
        repeat(64){i-> val pts=1_000_000L+i*16_667L;val now=pts*1000+12_000_000L
            assertTrue(p.target(now,pts,0,true) in now..now+17_000_000L) }
        val now=8_000_000_000L
        assertTrue(p.target(now,7_990_000L,0,true) in now..now+17_000_000L)
        assertEquals(0f,p.estimatedFps,0.1f)
    }
    @Test fun learnsFilmCadenceWithoutQueueGrowth() {
        val p=FramePacer(60,60f)
        repeat(100) { i ->
            val pts=1_000_000L+i*41_667L
            val now=pts*1000+12_000_000L+(i%3)*1_000_000L
            val target=p.target(now,pts,0,true)
            assertTrue(target in now..now+17_000_000L)
        }
        assertEquals(24f,p.estimatedFps,0.1f)
    }
    @Test fun lateFramesDoNotBuildAPlayoutQueue() {
        val p=FramePacer(60,60f)
        repeat(150) { i ->
            val pts=1_000_000L+i*41_667L
            val now=pts*1000+20_000_000L+if(i%15==0)35_000_000L else 0L
            val target=p.target(now,pts,now-2_000_000L,true)
            assertTrue(target in now..now+17_000_000L)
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
        assertTrue(p.target(now,pts,0,true) in now..now+17_000_000L)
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
            if(i>=3)assertTrue(target in now..now+17_000_000L)
        }
        assertEquals(60f,p.estimatedFps,0.1f)
    }
    @Test fun smoothsAlternatingEncoderDelayWithoutGrowingQueue() {
        val p=FramePacer(60,60f)
        var previous=0L
        var maxGap=0L
        repeat(120) { i ->
            val pts=1_000_000L+i*16_667L
            val now=pts*1000+12_000_000L+if(i%2==0)0L else 9_000_000L
            val due=p.target(now,pts,0,true)
            assertTrue(due in now..now+17_000_000L)
            if(i>60)maxGap=maxOf(maxGap,due-previous)
            previous=due
        }
        assertTrue(maxGap<20_000_000L)
    }
    @Test fun recentVsyncAlignsAndRefreshChangeDoesNotExtendBudget() {
        val p=FramePacer(60,60f)
        val period=16_666_666L
        var aligned=0
        repeat(120) { i ->
            val pts=1_000_000L+i*16_667L
            val now=pts*1000+10_000_000L+(i%3)*1_000_000L
            val phase=now/period*period
            val due=p.target(now,pts,phase,true)
            assertTrue(due in now..now+17_000_000L)
            if(p.lastAligned) {
                aligned++
                assertEquals(0L,(due-phase)%period)
            }
        }
        assertTrue(aligned>60)
        p.updateRefreshRate(120f)
        val now=3_040_000_000L
        val newPeriod=8_333_333L
        val phase=now/newPeriod*newPeriod
        val due=p.target(now,3_000_000L,phase,true)
        assertTrue(due in now..now+17_000_000L)
        if(p.lastAligned)assertEquals(0L,(due-phase)%newPeriod)
    }

    @Test fun staleVsyncFallsBackAndLateFrameBypasses() {
        val p=FramePacer(60,60f)
        val now=1_100_000_000L
        val due=p.target(now,1_000_000L,now-200_000_000L,true)
        assertFalse(p.lastAligned)
        assertTrue(due in now..now+17_000_000L)
        val later=now+20_000_000L
        assertEquals(later,p.target(later,1_016_667L,later-2_000_000L,true,late=true))
        assertTrue(p.lastBypassed)
        assertFalse(p.lastAligned)
    }

    @Test fun balancedFastTimingSmoothsJitterWithTwelveMillisecondCap() {
        val p=FramePacer(60,60f)
        var previous=0L
        var maxGap=0L
        var timed=0
        repeat(120) { i ->
            val pts=1_000_000L+i*16_667L
            val now=pts*1000+12_000_000L+if(i%2==0)0L else 9_000_000L
            val timing=PlaybackTimingPolicy.choose(60,p.estimatedFps,true,now-1_000_000L,17_000_000L)
            assertEquals(0L,timing.phaseNs)
            assertEquals(12_000_000L,timing.budgetNs)
            val due=p.target(now,pts,timing.phaseNs,true,remainingNs=timing.budgetNs)
            assertTrue(due in now..now+12_000_000L)
            if(due>now)timed++
            if(i>60)maxGap=maxOf(maxGap,due-previous)
            previous=due
        }
        assertTrue(timed>0)
        assertTrue(maxGap<22_000_000L)
    }

    @Test fun timingPolicyPreservesFilmPhaseAndLateFrameBypass() {
        val timing=PlaybackTimingPolicy.choose(60,24f,true,123L,17_000_000L)
        assertEquals(123L,timing.phaseNs)
        assertEquals(17_000_000L,timing.budgetNs)
        assertEquals(0L,PlaybackTimingPolicy.choose(60,24f,false,123L,17_000_000L).phaseNs)
        assertEquals(0L,PlaybackTimingPolicy.choose(60,60f,true,123L,0L).budgetNs)
        assertEquals(8_333_333L,PlaybackTimingPolicy.choose(120,120f,true,123L,17_000_000L).budgetNs)
        val p=FramePacer(60,60f)
        val now=1_025_000_000L
        assertEquals(now,p.target(now,1_000_000L,0,true,late=true,remainingNs=12_000_000L))
        assertEquals(now,p.target(now,1_016_667L,0,false,remainingNs=12_000_000L))
    }

    @Test fun highRefreshBudgetNeverExceedsOneSourceFrame() {
        val p=FramePacer(120,120f)
        repeat(100) { i ->
            val pts=1_000_000L+i*8333L
            val now=pts*1000+10_000_000L+(i%3)*1_000_000L
            assertTrue(p.target(now,pts,now-1_000_000L,true) in now..now+8_666_667L)
        }
    }

    @Test fun gamesAndDiscontinuitiesStayBounded() {
        val p=FramePacer(60,60f)
        repeat(30) { i ->
            val pts=1_000_000L+i*16_667L
            val now=pts*1000+10_000_000L
            assertTrue(p.target(now,pts,0,true) in now..now+17_000_000L)
        }
        assertEquals(60f,p.estimatedFps,0.1f)
        assertTrue(p.target(5_000_000_000L,5_000_000L,0,true)<=5_017_000_000L)
        assertEquals(0f,p.estimatedFps,0.1f)
        assertEquals(6_000_000_000L,p.target(6_000_000_000L,6_000_000L,0,false))
    }
}
