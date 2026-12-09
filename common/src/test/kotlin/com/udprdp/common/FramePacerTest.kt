package com.udprdp.common
import org.junit.Assert.*
import org.junit.Test
class FramePacerTest {
    @Test fun autoCadenceSwitchesOnlyAfterSustainedSourceRateAndReturnsToSixty() {
        val p=FramePacer(60,60f,14_000_000L)
        var pts=1_000_000L
        fun frames(count:Int,step:Long):Int {
            var shown=0
            repeat(count) {
                pts+=step
                val target=p.autoPresentationPts(pts)
                if(target!=FramePacer.SKIP_AUTO_FRAME) {
                    shown++
                    val now=pts*1000+12_000_000L
                    assertTrue(p.target(now,target,now-1_000_000L,true,remainingNs=14_000_000L) in now..now+14_000_000L)
                }
            }
            return shown
        }
        assertEquals(180,frames(180,16_667L))
        assertEquals(60,p.autoFps)
        frames(30,33_333L)
        assertEquals(60,p.autoFps)
        frames(120,16_667L)
        assertEquals(60,p.autoFps)
        frames(140,25_000L)
        assertEquals(30,p.autoFps)
        assertEquals(40,p.autoSourceFps)
        assertTrue(frames(120,25_000L) in 89..91)
        assertTrue(frames(120,33_333L) in 119..120)
        frames(60,16_667L)
        assertEquals(30,p.autoFps)
        frames(240,16_667L)
        assertEquals(60,p.autoFps)
        assertEquals(120,frames(120,16_667L))
        p.reset()
        assertEquals(60,p.autoFps)
        assertEquals(0,p.autoSourceFps)
    }
    @Test fun autoHandlesAlternatingVsyncAndDiscontinuitiesWithoutIncreasingPacerBudget() {
        val p=FramePacer(60,60f,14_000_000L)
        var pts=1_000_000L
        repeat(40) { pts+=if(it%2==0)16_667L else 33_333L;p.autoPresentationPts(pts) }
        assertEquals(60,p.autoFps)
        pts+=250_000L;p.autoPresentationPts(pts)
        repeat(40) { pts+=if(it%2==0)16_667L else 33_333L;p.autoPresentationPts(pts) }
        assertEquals(60,p.autoFps)
        repeat(100) { pts+=if(it%2==0)16_667L else 33_333L;p.autoPresentationPts(pts) }
        assertEquals(30,p.autoFps)
        var shown=0
        repeat(120) {
            pts+=if(it%2==0)16_667L else 33_333L
            if(p.autoPresentationPts(pts)!=FramePacer.SKIP_AUTO_FRAME)shown++
        }
        assertTrue(shown in 89..91)
        pts+=250_000L
        assertNotEquals(FramePacer.SKIP_AUTO_FRAME,p.autoPresentationPts(pts))
        assertEquals(0,p.autoSourceFps)
        assertEquals(30,p.autoFps)
    }
    @Test fun autoLeavesTheOriginalSixtyFpsPacerUnchanged() {
        val baseline=FramePacer(60,60f,14_000_000L)
        val candidate=FramePacer(60,60f,14_000_000L)
        repeat(240) {
            val pts=1_000_000L+it*16_667L
            val now=pts*1000+12_000_000L
            val selected=candidate.autoPresentationPts(pts)
            assertEquals(pts,selected)
            assertEquals(baseline.target(now,pts,now-1_000_000L,true),candidate.target(now,selected,now-1_000_000L,true))
        }
        assertEquals(60,candidate.autoFps)
    }
    @Test fun sessionCapDefaultsPreserveOldPolicyAndCustomIsBounded() {
        for(fps in listOf(30,60,90,120))for(gaming in listOf(false,true))for(usb in listOf(false,true)) {
            val expected=if(gaming && fps==60)14 else if(usb)15 else 17
            for(value in listOf(Int.MIN_VALUE,-1,0,31,Int.MAX_VALUE))
                assertEquals(expected,FramePacer.resolveWaitMs(value,fps,gaming,usb))
            for(value in 1..30)assertEquals(value,FramePacer.resolveWaitMs(value,fps,gaming,usb))
        }
    }
    @Test fun selectedCapsRespectAgeBudgetAndBypassWithoutChangingCadence() {
        for(fps in listOf(30,60,90,120))for(ms in 1..30) {
            val p=FramePacer(fps,60f,FramePacer.resolveWaitMs(ms,fps,true)*1_000_000L)
            repeat(80) { i ->
                val pts=1_000_000L+i*(1_000_000L/fps)
                val now=pts*1000+12_000_000L+(i%3)*1_000_000L
                val remaining=if(i%7==0)500_000L else Long.MAX_VALUE
                val due=p.target(now,pts,now-1_000_000L,true,remainingNs=remaining)
                assertTrue(due in now..now+minOf(ms*1_000_000L,remaining))
            }
            assertEquals(fps.toFloat(),p.estimatedFps,0.1f)
            val now=10_000_000_000L
            assertEquals(now,p.target(now,9_900_000L,0,true,late=true))
            assertEquals(now,p.target(now,9_900_001L,0,false))
        }
    }
    @Test fun extendedManualCapUsesExistingAgeBudgetAndAtMostTwoPeriods() {
        for(fps in listOf(30,60,90,120)) {
            val period=1_000_000_000L/fps
            val limit=minOf(30_000_000L,2*period+333_334L)
            val budget=PipelineBudget(fps,30_000_000L)
            assertEquals(limit,budget.pacingBudget(-1,0))
            assertEquals(1_000_000L,budget.pacingBudget(-1,budget.decodeQueueNs-1_000_000L))
            assertEquals(0L,budget.pacingBudget(150_000,0))
            assertEquals(minOf(17_000_000L,period+333_334L),PipelineBudget(fps).pacingBudget(-1,0))
        }
        val pacer=FramePacer(30,60f,30_000_000L)
        var maximum=0L
        repeat(160) { i ->
            val pts=1_000_000L+i*33_333L
            val now=pts*1000+12_000_000L+if(i%2==0)0L else 24_000_000L
            val due=pacer.target(now,pts,0,true,remainingNs=30_000_000L)
            assertTrue(due in now..now+30_000_000L)
            maximum=maxOf(maximum,due-now)
        }
        assertTrue(maximum>17_000_000L)
    }
    @Test fun fourteenMillisecondGameCapDoesNotWaitForOutOfBudgetVsync() {
        val baseline=FramePacer(60,60f)
        val candidate=FramePacer(60,60f,14_000_000L)
        val now=1_010_000_000L
        val vsync=now-1_000_000L
        val pts=1_000_000L
        val original=baseline.target(now,pts,vsync,true)
        val bounded=candidate.target(now,pts,vsync,true)
        assertTrue(original>now+14_000_000L)
        assertTrue(baseline.lastAligned)
        assertTrue(bounded in now..now+14_000_000L)
        assertFalse(candidate.lastAligned)
        assertEquals(now+20_000_000L,candidate.target(now+20_000_000L,pts+16_667L,vsync+16_666_666L,true,late=true))
    }
    @Test fun fourteenMillisecondGameCapRespectsTighterAgeBudgetAndLearnsCadence() {
        for(hz in listOf(59.94f,60f)) {
            val p=FramePacer(60,hz,14_000_000L)
            val period=(1_000_000_000.0/hz).toLong()
            var previous=0L
            var aligned=0
            repeat(180) { i ->
                val pts=1_000_000L+i*16_667L
                val now=pts*1000+12_000_000L+(i%3)*1_000_000L
                val phase=now/period*period
                val limit=if(i%7==0)6_000_000L else 14_000_000L
                val due=p.target(now,pts,phase,true,remainingNs=limit)
                assertTrue(due in now..now+limit)
                assertTrue(due>=previous)
                if(p.lastAligned){aligned++;assertEquals(0L,(due-phase)%period)}
                previous=due
            }
            assertTrue(aligned>0)
            assertEquals(60f,p.estimatedFps,0.1f)
        }
    }
    @Test fun gamingBudgetSmoothsSixtyFpsWithoutExtraBuffer(){
        val p=FramePacer(60,60f,5_000_000L)
        var previous=0L
        repeat(120){i->
            val pts=1_000_000L+i*16_667L
            val now=pts*1000+12_000_000L+if(i%2==0)0L else 4_000_000L
            val due=p.target(now,pts,0,true,remainingNs=5_000_000L)
            assertTrue(due in now..now+5_000_000L)
            if(i>60)assertTrue(kotlin.math.abs(due-previous-16_667_000L)<1_000_000L)
            previous=due
        }
        assertEquals(60f,p.estimatedFps,0.1f)
        val now=4_000_000_000L
        assertEquals(now,p.target(now,3_990_000L,0,true,late=true,remainingNs=5_000_000L))
    }
    @Test fun boundedGamingBudgetSmoothsSixMillisecondJitter(){
        val p=FramePacer(60,59.94f,8_000_000L)
        var previous=0L
        repeat(120){i->
            val pts=1_000_000L+i*16_667L
            val now=pts*1000+12_000_000L+if(i%2==0)0L else 6_000_000L
            val due=p.target(now,pts,0,true,remainingNs=8_000_000L)
            assertTrue(due in now..now+8_000_000L)
            if(i>60)assertTrue(kotlin.math.abs(due-previous-16_667_000L)<1_000_000L)
            previous=due
        }
    }
    @Test fun gamingPhaseCanAlignAt5994WithoutMoreThanOneFrame(){
        val p=FramePacer(60,59.94f)
        val period=(1_000_000_000.0/59.94f).toLong()
        var aligned=0
        repeat(180){i->
            val pts=1_000_000L+i*16_667L
            val now=pts*1000+12_000_000L+(i%3)*1_000_000L
            val phase=now/period*period
            val due=p.target(now,pts,phase,true,remainingNs=17_000_000L)
            assertTrue(due in now..now+17_000_000L)
            if(p.lastAligned){aligned++;assertEquals(0L,(due-phase)%period)}
        }
        assertTrue(aligned>60)
        val now=5_000_000_000L
        assertEquals(now,p.target(now,4_900_000L,now-1_000_000L,true,late=true))
    }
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
            val due=p.target(now,pts,0,true,remainingNs=12_000_000L)
            assertTrue(due in now..now+12_000_000L)
            if(due>now)timed++
            if(i>60)maxGap=maxOf(maxGap,due-previous)
            previous=due
        }
        assertTrue(timed>0)
        assertTrue(maxGap<22_000_000L)
    }

    @Test fun lateAndInteractivePicturesBypassPacing() {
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
