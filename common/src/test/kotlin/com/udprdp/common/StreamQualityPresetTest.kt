package com.udprdp.common
import org.junit.Assert.*
import org.junit.Test

class StreamQualityPresetTest {
    @Test fun fixedQualityAndUiMapping() {
        assertEquals(listOf("Скорость","Баланс","Качество"),StreamQualityPreset.entries.map{it.label})
        assertEquals(listOf(StreamResolution.HD,StreamResolution.FULL_HD,StreamResolution.NATIVE),StreamQualityPreset.entries.map{it.resolution})
        assertEquals(listOf(720,1080,0),StreamQualityPreset.entries.map{it.resolution.shortEdge})
        assertEquals(listOf(60,60,30),StreamQualityPreset.entries.map{it.fps})
        assertEquals(listOf(8,12,16),StreamQualityPreset.entries.map{it.mbps})
        assertEquals(listOf(2,1,0),StreamQualityPreset.entries.map{it.resolutionIndex})
        assertEquals(listOf(1,1,0),StreamQualityPreset.entries.map{it.fpsIndex})
    }
}
