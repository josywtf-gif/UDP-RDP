package com.udprdp.common
import org.junit.Assert.*
import org.junit.Test
class ContinuityBudgetTest {
    @Test fun audioTargetCanReachActualStartThreshold() {
        assertEquals(1200,AudioPlayoutBudget.effectiveTarget(1200,1200,2160))
        assertEquals(2160,AudioPlayoutBudget.effectiveTarget(1200,2160,2160))
        assertEquals(1000,AudioPlayoutBudget.effectiveTarget(1200,2160,1000))
        assertEquals(3360,AudioPlayoutBudget.totalFor(2160))
        assertEquals(2640,AudioPlayoutBudget.totalFor(1200))
    }
    @Test fun audioBudgetGrowsOnlyOnStarvationAndShrinksSlowly() {
        val b=AudioPlayoutBudget()
        assertEquals(1200,b.update(0,false))
        assertEquals(2640,b.totalFrames)
        assertEquals(1440,b.update(10,true))
        assertEquals(1440,b.update(100,true))
        assertEquals(1680,b.update(1100,true))
        assertEquals(1920,b.update(2200,true))
        assertEquals(3360,b.totalFrames)
        assertEquals(1920,b.update(15000,false))
        assertEquals(1680,b.update(17200,false))
        assertEquals(1440,b.update(22200,false))
        assertEquals(1200,b.update(27200,false))
    }
    @Test fun audioBurstFitsWithoutDiscardOrPrematureSilence() {
        val b=AudioPlayoutBudget()
        val q=AudioJitterBuffer(AudioPlayoutBudget.MAX_FRAMES)
        repeat(4){q.offer(it,ByteArray(960),0,it.toLong()+1,it.toLong()+1)}
        q.trim(b.totalFrames-b.targetFrames,5L)
        assertEquals(960,q.frames)
        assertEquals(0,q.takeDiscarded())
        assertFalse(AudioPlayoutBudget.needsConcealment(true,480))
        assertFalse(AudioPlayoutBudget.needsConcealment(false,0))
        assertTrue(AudioPlayoutBudget.needsConcealment(true,144))
    }
    @Test fun lateReorderedPacketCanStillMeetActualDeadline() {
        val q=AudioJitterBuffer(AudioPlayoutBudget.MAX_FRAMES)
        val out=ByteArray(960)
        q.offer(1,ByteArray(960),0,1,1)
        assertEquals(960,q.take(out,2,1200))
        q.offer(3,ByteArray(960),0,10_000_001,3)
        assertEquals(AudioJitterBuffer.WAIT,q.take(out,20_000_003,480))
        q.offer(2,ByteArray(960),0,5_000_001,20_000_004)
        assertEquals(960,q.take(out,20_000_005,240))
        assertEquals(0,q.takeMissing())
    }
    @Test fun transportPressureExpiresAndDoesNotAccumulateAcrossQuietWindows() {
        val p=LinkPressure()
        p.observePressure(100,1)
        p.observePressure(1500,1)
        assertFalse(p.congested(1500))
        p.observePressure(1700,1)
        assertTrue(p.congested(1700))
        assertTrue(p.congested(3199))
        assertFalse(p.congested(3200))
    }
    @Test fun severeRecoveryLossReusesExistingPressureAndFecHold() {
        val p=LinkPressure()
        val fec=FecPolicy()
        fun feedback(expired:Long,missing:Long)=VideoLinkFeedback(1,350,0,missing,expired,0,1,3,1,0)
        assertFalse(feedback(0,60).severeRecoveryLoss())
        assertFalse(feedback(1,5).severeRecoveryLoss())
        assertTrue(feedback(1,6).severeRecoveryLoss())
        assertTrue(feedback(2,16).severeRecoveryLoss())
        assertFalse(feedback(1,7).receiverPressure())
        // Replay the first two loss windows from v1.0.242 (730 ms apart).
        p.observeRecoveryLoss(1000,feedback(1,7).severeRecoveryLoss())
        assertFalse(p.congested(1000))
        assertEquals(3,fec.update(1000,true,p.congested(1000)))
        p.observeRecoveryLoss(1730,feedback(1,12).severeRecoveryLoss())
        assertTrue(p.congested(1730))
        assertEquals(2,fec.update(1730,true,p.congested(1730)))
        p.observeRecoveryLoss(3000,false)
        assertTrue(p.congested(3229))
        assertFalse(p.congested(3230))
        p.observeRecoveryLoss(4000,true)
        p.observeRecoveryLoss(4500,false)
        p.observeRecoveryLoss(5000,true)
        assertFalse(p.congested(5000))
        p.observeRecoveryLoss(6501,true)
        assertFalse(p.congested(6501))
        assertEquals(3,fec.update(6501,false,p.congested(6501)))
    }
    @Test fun expandedJitterWindowRetainsNinePackets() {
        val q=AudioJitterBuffer(2160)
        repeat(9){q.offer(it,ByteArray(960),0,it.toLong()+1,it.toLong()+1)}
        assertEquals(2160,q.frames)
        assertEquals(0,q.takeDiscarded())
    }
    @Test fun fractionalPcmRateIsBoundedAndStereoAligned() {
        val a=PcmRateAdapter();val input=ByteArray(960);val output=ByteArray(976)
        var frames=0
        repeat(200){val n=a.convert(input,output,48240);assertEquals(0,n%4);frames+=n/4}
        assertTrue(frames in 47760..47763)
        a.reset();frames=0
        repeat(200){frames+=a.convert(input,output,47760)/4}
        assertTrue(frames in 48240..48242)
    }
}
