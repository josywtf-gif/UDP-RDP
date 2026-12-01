package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class AudioContinuityTest {
    @Test fun fadePreservesStereoAndEndsAtOriginalSample() {
        val data=ByteArray(48*4)
        AudioPcmFade.blend(data,0,data.size,12000,-12000)
        assertEquals(11750,AudioPcmFade.sample(data,0))
        assertEquals(-11750,AudioPcmFade.sample(data,2))
        assertEquals(0,AudioPcmFade.sample(data,data.size-4))
    }
    @Test fun sustainedDriftOnly() {
        val g=AudioDriftGovernor()
        repeat(99){g.sample(1300)}
        assertEquals(48048,g.sample(1300))
        repeat(1000){g.sample(1300)}
        assertTrue(g.sample(1300)==null)
    }
}
