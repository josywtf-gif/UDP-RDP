package com.udprdp.common
import org.junit.Assert.*
import org.junit.Test
class FramePacerTest {
    @Test fun smallReadyJitterAcrossVsyncDoesNotSkipAWholePeriod() {
        for(hz in listOf(59.94f,60f)) {
            val period=(1_000_000_000.0/hz).toLong()
            val pacer=FramePacer(60,hz,smoothVsync=true)
            var previous=0L
            repeat(180) { i ->
                val slot=1_040_000_000L+i*period
                // Every eighth picture becomes ready 2 ms after VSync instead
                // of 2 ms before. The source PTS stays regular throughout.
                val missed=i%8==0
                val now=slot+if(missed)2_000_000L else -2_000_000L
                val pts=1_000_000L+i*period/1000L
                val target=pacer.target(now,pts,if(missed)slot else slot-period,true)
                assertTrue(target in now..now+17_000_000L)
                if(i>=24) {
                    assertTrue(target-previous in period-1_000_000L..period+2_000_000L)
                    if(missed)assertEquals(now,target)
                    if(i%8==2)assertEquals(slot,target)
                    assertEquals(target==slot,pacer.lastAligned)
                }
                previous=target
            }
        }
    }

    @Test fun smoothVsyncRespectsBudgetAndLeavesUnrelatedTimelinesAlone() {
        val slot=1_440_000_000L
        val now=slot+2_000_000L
        fun warmed(hz:Float=60f,smooth:Boolean=true):FramePacer {
            val p=FramePacer(60,hz,smoothVsync=smooth)
            val period=(1_000_000_000.0/hz).toLong()
            repeat(24) { i ->
                val vsync=slot-(24-i)*1_000_000_000L/60
                p.target(vsync-2_000_000L,1_000_000L+i*1_000_000L/60,vsync-period,true)
            }
            return p
        }
        fun unchanged(hz:Float=60f,schedule:(FramePacer)->Long) {
            assertEquals(schedule(warmed(hz,false)),schedule(warmed(hz,true)))
        }
        unchanged { it.target(now,1_400_000L,0L,true) }
        unchanged { it.target(now,1_400_000L,now-55_000_000L,true) }
        unchanged { it.target(now,1_433_333L,slot,true) }
        unchanged(120f) { it.target(now,1_400_000L,slot,true) }
        unchanged { it.reset();it.target(now,1_400_000L,slot,true) }
        assertEquals(now,warmed().target(now,1_400_000L,slot,true,late=true))
        assertEquals(now,warmed().target(now,1_400_000L,slot,false))
        val early=slot-7_000_000L
        for(budget in listOf(0L,250_000L,3_000_000L)) {
            val target=warmed().target(early,1_400_000L,slot-16_666_666L,true,remainingNs=budget)
            assertTrue(target in early..early+budget)
        }
    }

    @Test fun usbDefaultIs12WifiDefaultsUnchangedAndCustomIsBounded() {
        for(fps in listOf(30,60,90,120))for(gaming in listOf(false,true))for(usb in listOf(false,true)) {
            val expected=if(usb)12 else if(gaming && fps==60)14 else 17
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
