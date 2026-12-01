package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class RenderDiagnosticsTest {
    @Test fun matchesPtsAndMeasuresSeparateStages() {
        val d=RenderDiagnostics()
        repeat(60) { i ->
            val ready=1_000_000_000L+i*16_666_667L
            d.schedule(i.toLong(),ready,ready+5_000_000)
            d.rendered(i.toLong(),ready+7_000_000,ready+8_000_000)
        }
        val stats=d.snapshot()
        assertEquals(12,stats.size)
        assertEquals(16.666667,stats[1]!!,0.001)
        assertEquals(16.666667,stats[3]!!,0.001)
        assertEquals(2.0,stats[5]!!,0.001)
        assertEquals(1.0,stats[6]!!,0.001)
        assertEquals(60.0,stats[7]!!,0.001)
        assertEquals(60.0,stats[8]!!,0.001)
        assertEquals(0.0,stats[9]!!,0.001)
    }

    @Test fun flushAndUnmatchedCallbacksDoNotPolluteIntervals() {
        val d=RenderDiagnostics()
        d.schedule(1,100,200);d.reset()
        d.rendered(1,220,240)
        d.schedule(2,1000,2000);d.rendered(2,2200,2400)
        val stats=d.snapshot()
        assertNull(stats[0])
        assertEquals(1.0,stats[8]!!,0.0)
        assertEquals(1.0,stats[9]!!,0.0)
    }

    @Test fun pendingCallbacksAreBounded() {
        val d=RenderDiagnostics()
        repeat(200){d.schedule(it.toLong(),1000L+it,2000L+it)}
        val stats=d.snapshot()
        assertEquals(72.0,stats[11]!!,0.0)
    }
}
