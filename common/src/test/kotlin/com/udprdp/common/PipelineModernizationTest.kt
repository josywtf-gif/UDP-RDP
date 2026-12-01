package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class PipelineModernizationTest {
    @Test fun directLeaseReuseAndNoDoubleReturn(){
        val p=VideoBufferPool()
        val a=p.acquire(5000);val b=p.acquire(5000)
        assertTrue(a.buffer.isDirect);assertNotSame(a.buffer,b.buffer)
        val old=a.buffer;a.close();a.close()
        val c=p.acquire(6000);assertSame(old,c.buffer);assertEquals(6000,c.buffer.limit())
        val d=p.acquire(6000);assertNotSame(c.buffer,d.buffer)
        b.close();c.close();d.close();assertEquals(1L,p.stats().reused)
    }
    @Test fun budgetCapsPacingAndUnknownClock(){
        val b=PipelineBudget(60)
        assertEquals(0L,b.pacingBudget(100000,10000000))
        assertTrue(b.pacingBudget(-1,5000000)>0)
        assertEquals(0L,b.pacingBudget(-1,60000000))
        val p=FramePacer(60,60f)
        assertEquals(1000000000L,p.target(1000000000,990000,990000000,true,remainingNs=0))
    }
    @Test fun audioDriftIsBoundedAndResets(){
        val g=AudioDriftGovernor()
        var rate=48000
        repeat(2000){g.sample(1100)?.let{rate=it}}
        assertEquals(48240,rate)
        g.reset()
        repeat(2000){g.sample(100)?.let{rate=it}}
        assertEquals(47760,rate)
    }
}
