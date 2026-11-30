package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class VideoRatePolicyTest {
    @Test fun fixedModeNeverLowersQuality() {
        val p=VideoRatePolicy(16_000_000,100_000,false)
        repeat(30) { assertEquals(16_000_000,p.update(it*250L,true)) }
    }

    @Test fun isolatedLossDoesNotLowerQuality() {
        val p=VideoRatePolicy(10_000_000,100_000,true)
        for(t in 0L..12000L step 3000L) assertEquals(10_000_000,p.update(t,true))
    }

    @Test fun sustainedLossHasFloorAndRecovery() {
        val p=VideoRatePolicy(10_000_000,100_000,true)
        assertEquals(10_000_000,p.update(0,true))
        assertEquals(10_000_000,p.update(250,true))
        assertEquals(9_000_000,p.update(500,true))
        assertEquals(9_000_000,p.update(750,true))
        for(t in 1000L..20000L step 250L) assertTrue(p.update(t,true)>=7_000_000)
        assertEquals(7_000_000,p.update(20001,false))
        assertEquals(8_000_000,p.update(24000,false))
        assertEquals(9_000_000,p.update(26000,false))
        assertEquals(10_000_000,p.update(28000,false))
    }

    @Test fun codecMinimumIsRespected() {
        val p=VideoRatePolicy(10_000_000,9_500_000,true)
        repeat(20) { assertTrue(p.update(it*500L,true)>=9_500_000) }
    }
}
