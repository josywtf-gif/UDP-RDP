package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class CompatibleVideoSizesTest {
    @Test fun tallScreenPreservesRequestedShortEdgeBeforeFallback() {
        val tiers=CompatibleVideoSizes.shortEdges(2712,1220,1080)
        assertEquals(1080,tiers.first())
        assertEquals(720,tiers.last())
        assertTrue(tiers.zipWithNext().all { (a,b)->a>b })
        assertTrue(tiers.size<=12)
        val sizes=CompatibleVideoSizes.aligned(2712,1220,1080,2,2)
        assertEquals(StreamResolution.Dimensions(2400,1080),sizes.first())
        assertTrue(sizes.all{it.width<=2712 && it.height<=1220})
    }

    @Test fun nativeQualityNeverUpscalesAndRotationKeepsShortEdge() {
        assertEquals(listOf(540),CompatibleVideoSizes.shortEdges(960,540,1080))
        val native=CompatibleVideoSizes.aligned(2712,1220,1220,2,2)
        assertEquals(StreamResolution.Dimensions(2712,1220),native.first())
        val portrait=CompatibleVideoSizes.aligned(1220,2712,1080,16,16)
        val landscape=CompatibleVideoSizes.aligned(2712,1220,1080,16,16)
        assertEquals(portrait.first().width,landscape.first().height)
        assertEquals(portrait.first().height,landscape.first().width)
        assertEquals(1080,CompatibleVideoSizes.shortEdges(1220,2712,1080).first())
    }

    @Test fun actualTallSourceOffersCommonDecoderLimits() {
        val tiers=CompatibleVideoSizes.shortEdges(1156,2510,1080)
        assertEquals(1080,tiers.first())
        val limit=(2160L*1156/2510).toInt()
        assertTrue(limit in tiers)
        assertTrue(CompatibleVideoSizes.aligned(1156,2510,limit,2,2).all{it.height<=2160})
        assertEquals(tiers,CompatibleVideoSizes.shortEdges(2510,1156,1080))
        assertEquals(1156,CompatibleVideoSizes.shortEdges(1156,2510,1156).first())
    }

    @Test fun protocolLimitAndAlternateHardwareCodecAreRespected() {
        val top=CompatibleVideoSizes.shortEdges(5120,1440,1440).first()
        assertTrue(CompatibleVideoSizes.aligned(5120,1440,top,2,2).all{it.width<=4096})
        assertEquals(listOf("video/avc","video/hevc"),CompatibleVideoSizes.codecOrder("video/avc"))
        assertEquals(listOf("video/hevc","video/avc"),CompatibleVideoSizes.codecOrder("video/hevc"))
        assertTrue(CompatibleVideoSizes.shortEdges(2712,1220,1220).size*2*2<=48)
    }
}
