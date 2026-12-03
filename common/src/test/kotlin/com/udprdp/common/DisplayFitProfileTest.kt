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
    @Test fun qualityFitIsBoundedByPhysicalDisplayAndQhd() {
        val expected=DisplayFitProfile(2048,1152,384)
        assertEquals(expected,DisplayFitProfile.fromShortEdge(1440,2510,1156))
        assertEquals(expected,DisplayFitProfile.fromShortEdge(0,1156,2510))
        assertEquals("1152x2048",expected.naturalSize(1156,2510))
        assertEquals(DisplayFitProfile(1920,1080,360),DisplayFitProfile.fromShortEdge(1440,2400,1080))
        assertEquals(DisplayFitProfile(2144,1206,402),DisplayFitProfile.fromShortEdge(1440,2712,1220))
        assertEquals(DisplayFitProfile(2560,1440,480),DisplayFitProfile.fromShortEdge(1440,3840,2160))
        assertEquals(DisplayFitProfile(1280,720,240),DisplayFitProfile.fromShortEdge(1440,1280,1000))
        assertEquals(DisplayFitProfile(1280,720,240),DisplayFitProfile.fromShortEdge(720,2510,1156))
        assertEquals(DisplayFitProfile(1920,1080,360),DisplayFitProfile.fromShortEdge(1080,2510,1156))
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
