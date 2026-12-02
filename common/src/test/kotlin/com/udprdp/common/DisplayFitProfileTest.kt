package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class DisplayFitProfileTest {
    @Test fun profilesUseExactSixteenByNine() {
        assertEquals(DisplayFitProfile(1280,720,240),DisplayFitProfile.fromShortEdge(720))
        assertEquals(DisplayFitProfile(1920,1080,360),DisplayFitProfile.fromShortEdge(1080))
        assertEquals(DisplayFitProfile(2560,1440,480),DisplayFitProfile.fromShortEdge(1440))
        assertEquals(DisplayFitProfile.fromShortEdge(1440),DisplayFitProfile.fromShortEdge(StreamResolution.NATIVE.shortEdge))
    }
    @Test fun fittingPreservesEitherNaturalOrientation() {
        val p=DisplayFitProfile.fromShortEdge(1080)
        assertEquals("1080x1920",p.naturalSize(1440,3200))
        assertEquals("1920x1080",p.naturalSize(3200,1440))
        assertTrue(p.matches(1920,1080,360))
        assertTrue(p.matches(1080,1920,360))
        assertFalse(p.matches(1920,1080,240))
        assertFalse(p.matches(2400,1080,360))
    }
    @Test fun qualityPresetRemainsNativeWithoutFitting() {
        assertEquals(StreamResolution.NATIVE,StreamQualityPreset.QUALITY.resolution)
        assertEquals(DisplayFitProfile(2560,1440,480),DisplayFitProfile.fromShortEdge(StreamQualityPreset.QUALITY.resolution.shortEdge))
        assertEquals(3,StreamResolution.QHD.ordinal)
    }
}
