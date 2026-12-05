package com.udprdp.common
import org.junit.Assert.*
import org.junit.Test

class StreamQualityPresetTest {
    @Test fun encoderCap70ForAll60FpsModesWithoutChangingNegotiatedFps() {
        for(mime in listOf("video/avc","video/hevc")) for((width,height) in listOf(1280 to 720,2344 to 1080,2560 to 1440,1080 to 2344)) {
            for((fps,cap) in listOf(30 to 31f,60 to 70f)) {
                val mode=VideoMode(mime,width,height,fps)
                assertEquals(cap,mode.encoderMaxFps,0f)
                assertEquals(fps,mode.fps)
            }
        }
    }
    @Test fun onlyThirtyAndSixtyAreSelectableAndOldIndicesMigrate() {
        assertEquals(listOf(30,60),StreamQualityPreset.streamFps)
        for(oldIndex in listOf(1,2,3,99))assertEquals(1,StreamQualityPreset.normalizeFpsIndex(oldIndex))
        assertEquals(0,StreamQualityPreset.normalizeFpsIndex(0))
        assertEquals(30,StreamQualityPreset.normalizeFps(30))
        for(oldFps in listOf(60,90,120,0,240))assertEquals(60,StreamQualityPreset.normalizeFps(oldFps))
    }
    @Test fun resetBitrateUsesSelectedResolution() {
        assertEquals(8,StreamQualityPreset.forResolution(StreamResolution.HD).mbps)
        assertEquals(12,StreamQualityPreset.forResolution(StreamResolution.FULL_HD).mbps)
        assertEquals(16,StreamQualityPreset.forResolution(StreamResolution.QHD).mbps)
        assertEquals(16,StreamQualityPreset.forResolution(StreamResolution.NATIVE).mbps)
    }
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
