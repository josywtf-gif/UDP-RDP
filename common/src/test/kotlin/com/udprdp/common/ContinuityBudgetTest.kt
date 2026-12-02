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
    @Test fun emergencyRequiresEvidenceAndReturnsToPreset() {
        val g=EmergencyRateGovernor(12000000,4000000)
        assertEquals(12000000,g.update(0,true,0,false))
        g.loss(100);g.loss(300)
        assertEquals(8000000,g.update(300,true,0,false))
        assertEquals(8000000,g.update(500,true,500,false))
        assertEquals(5333333,g.update(1200,true,700,false))
        g.update(3000,false,0,true)
        assertEquals(7333333,g.update(6000,false,0,true))
        assertEquals(9333333,g.update(8000,false,0,true))
        assertEquals(11333333,g.update(10000,false,0,true))
        assertEquals(12000000,g.update(12000,false,0,true))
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
