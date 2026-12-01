package com.udprdp.common
import org.junit.Assert.*
import org.junit.Test
class FrameBudgetPressureTest {
    @Test fun videoAndIsolatedKeyDoNotTrigger(){
        val p=FrameBudgetPressure(60)
        repeat(30){i->assertFalse(p.observe(i*42L,1_000_000+i*41_667L,30_000,10_000,false))}
        val q=FrameBudgetPressure(60)
        repeat(30){i->assertFalse(q.observe(i*17L,1_000_000+i*16_667L,if(i==12)40_000 else 5_000,0,i==12))}
    }
    @Test fun sustainedFastCadenceSignalsBeforeOverflow(){
        val p=FrameBudgetPressure(60)
        val signals=(0..35).filter { i->p.observe(i*17L,1_000_000+i*16_667L,18_000,7_000,false) }
        assertTrue(signals.isNotEmpty())
        assertTrue(signals.first()<12)
        assertTrue(signals.size<=2)
    }
}
