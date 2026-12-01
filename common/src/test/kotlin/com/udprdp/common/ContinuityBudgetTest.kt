package com.udprdp.common
import org.junit.Assert.*
import org.junit.Test
class ContinuityBudgetTest {
    @Test fun audioBudgetGrowsOnlyOnStarvationAndShrinksSlowly() {
        val b=AudioPlayoutBudget()
        assertEquals(1440,b.update(0,false))
        assertEquals(1680,b.update(10,true))
        assertEquals(1680,b.update(100,true))
        assertEquals(1920,b.update(1100,true))
        assertEquals(1920,b.update(15000,false))
        assertEquals(1680,b.update(16100,false))
        assertEquals(1440,b.update(21100,false))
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
