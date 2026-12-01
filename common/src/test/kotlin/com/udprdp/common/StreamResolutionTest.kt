package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test
import com.udprdp.common.StreamResolution.Dimensions

class StreamResolutionTest {
    @Test fun standardSixteenByNine() {
        assertEquals(Dimensions(1280,720),StreamResolution.HD.dimensions(1920,1080,2,2))
        assertEquals(Dimensions(1920,1080),StreamResolution.FULL_HD.dimensions(2560,1440,2,2))
        assertEquals(Dimensions(720,1280),StreamResolution.HD.dimensions(1080,1920,2,2))
    }
    @Test fun tallPhoneKeepsSourceAspectAndRotation() {
        assertEquals(Dimensions(1600,720),StreamResolution.HD.dimensions(2400,1080,2,2))
        assertEquals(Dimensions(2400,1080),StreamResolution.FULL_HD.dimensions(3200,1440,2,2))
        assertEquals(Dimensions(720,1600),StreamResolution.HD.dimensions(1080,2400,2,2))
        assertEquals(Dimensions(1080,2400),StreamResolution.FULL_HD.dimensions(1440,3200,2,2))
    }
    @Test fun nativeAndSmallerSourcesAreNeverUpscaled() {
        assertEquals(Dimensions(2560,1440),StreamResolution.NATIVE.dimensions(2560,1440,2,2))
        assertEquals(Dimensions(2712,1220),StreamResolution.NATIVE.dimensions(2712,1220,2,2))
        assertEquals(Dimensions(1220,2712),StreamResolution.NATIVE.dimensions(1220,2712,2,2))
        assertEquals(Dimensions(960,540),StreamResolution.FULL_HD.dimensions(960,540,2,2))
        assertEquals(Dimensions(960,540),StreamResolution.HD.dimensions(960,540,2,2))
    }
    @Test fun alignmentOnlyRoundsDown() {
        assertEquals(Dimensions(1600,720),StreamResolution.HD.dimensions(2712,1220,16,16))
        assertEquals(Dimensions(2704,1216),StreamResolution.NATIVE.dimensions(2712,1220,16,16))
        assertEquals(Dimensions(720,1600),StreamResolution.HD.dimensions(1220,2712,16,16))
        assertEquals(Dimensions(960,720),StreamResolution.HD.dimensions(2048,1536,2,2))
        assertEquals(Dimensions(720,720),StreamResolution.HD.dimensions(1080,1080,2,2))
    }
    @Test fun intentValuesAreStable() {
        assertEquals(StreamResolution.NATIVE,StreamResolution.fromShortEdge(0))
        assertEquals(StreamResolution.FULL_HD,StreamResolution.fromShortEdge(1080))
        assertEquals(StreamResolution.HD,StreamResolution.fromShortEdge(720))
    }
}
