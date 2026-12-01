package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class AdaptiveRenderTest {
    @Test fun gameUsesDirectOutputAndStillLearnsCadence() {
        val p=FramePacer(60,60f)
        repeat(180){i->
            val pts=1_000_000L+i*16_667L
            val now=pts*1000+15_000_000L+(i%3)*2_000_000L
            assertEquals(now,p.target(now,pts,now-1_000_000L,true,adaptiveDirect=true))
            assertTrue(p.lastDirect)
            assertFalse(p.lastAligned)
        }
        assertEquals(60f,p.estimatedFps,0.1f)
    }
    @Test fun filmToGameAndRefreshSwitchStayBounded() {
        val p=FramePacer(60,60f)
        var pts=1_000_000L
        repeat(32){
            pts+=41_667
            val now=pts*1000+15_000_000L
            assertTrue(p.target(now,pts,0,true,adaptiveDirect=true) in now..now+17_000_000L)
        }
        assertEquals(24f,p.estimatedFps,0.1f)
        assertFalse(p.lastDirect)
        p.updateRefreshRate(120f)
        repeat(20){i->
            pts+=16_667
            val now=pts*1000+15_000_000L
            val target=p.target(now,pts,now-1_000_000L,true,adaptiveDirect=true)
            if(i>=3)assertEquals(now,target)
        }
        assertEquals(60f,p.estimatedFps,0.1f)
        assertTrue(p.lastDirect)
    }
    @Test fun slotConflictNeverDiscardsPicture() {
        val g=RenderSlotGate()
        val now=1_000_000_000L
        assertEquals(now+8_000_000,g.resolveOrDirect(now,now+8_000_000,now,60f,17_000_000))
        assertEquals(now+1_000_000,g.resolveOrDirect(now+1_000_000,now+9_000_000,now,60f,17_000_000))
        assertTrue(g.lastConflictBypassed)
        g.reset()
        assertFalse(g.lastConflictBypassed)
    }
    @Test fun diagnosticsSeparateDecoderReadyAndScheduledFrames() {
        val d=RenderDiagnostics(512)
        repeat(200){i->
            val now=1_000_000_000L+i*16_666_667L
            d.ready(now)
            if(i%2==0)d.schedule(i.toLong(),now,now,recordReady=false)
        }
        val stats=d.snapshot()
        assertEquals(16.666667,stats[3]!!,0.001)
        assertEquals(0.0,stats[11]!!,0.0)
    }
    @Test fun delayedCallbacksDoNotEvictNormalBatch() {
        val d=RenderDiagnostics(512)
        repeat(240){i->
            val ready=1_000_000_000L+i*16_666_667L
            d.schedule(i.toLong(),ready,ready)
        }
        repeat(240){i->
            val ready=1_000_000_000L+i*16_666_667L
            d.rendered(i.toLong(),ready+1_000_000L,ready+2_000_000_000L)
        }
        val stats=d.snapshot()
        assertEquals(240.0,stats[8]!!,0.0)
        assertEquals(0.0,stats[11]!!,0.0)
        // The vendor delivered all callbacks, but two seconds too late for reliable live cadence.
        assertNull(stats[7])
        assertNull(stats[0])
        assertEquals(100.0,stats[12]!!,0.001)
    }
}
