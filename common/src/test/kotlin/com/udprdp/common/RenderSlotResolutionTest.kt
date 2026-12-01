package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class RenderSlotResolutionTest {
    @Test fun immediateOutputDoesNotReserveAnUnknownSlot(){
        val g=RenderSlotGate()
        val now=1_000_000_000L
        assertEquals(now,g.resolve(now,now,now,60f,0)!!)
        assertEquals(now+1_000_000,g.resolve(now+1_000_000,now+1_000_000,now,60f,0)!!)
    }
    @Test fun triesNextSlotButNeverExceedsBudget(){
        val g=RenderSlotGate()
        val now=1_000_000_000L
        assertEquals(now+8_000_000,g.resolve(now,now+8_000_000,now,60f,17_000_000)!!)
        assertNull(g.resolve(now+1_000_000,now+9_000_000,now,60f,17_000_000))
        assertEquals(now+33_333_332,g.resolve(now+2_000_000,now+9_000_000,now,60f,40_000_000)!!)
    }
}
