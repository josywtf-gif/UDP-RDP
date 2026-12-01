package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class AdaptiveStreamPolicyTest {
    @Test fun repairedShardsDoNotReduceRate() {
        val p=AdaptiveStreamPolicy(12_000_000,100_000,true,12_000_000)
        repeat(30) {
            val d=p.update(it*500L,false,false,false,false,true,true,true)
            assertEquals(12_000_000,d.bitrate);assertEquals(3,d.parity)
        }
    }
    @Test fun staleSourceCannotRampOrMasqueradeAsSendPressure() {
        val p=AdaptiveStreamPolicy(12_000_000,100_000,true,9_000_000)
        repeat(20) {
            assertEquals(9_000_000,p.update(it*500L,false,true,false,false,false,true,false).bitrate)
        }
        assertTrue(p.update(10_000,false,false,false,false,false,true,true).bitrate>9_000_000)
    }
}
