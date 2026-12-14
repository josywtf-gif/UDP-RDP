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
    @Test fun resetBitrateUsesSelectedResolutionAndFps() {
        val expected=listOf(
            StreamResolution.HD to (4 to 6),
            StreamResolution.FULL_HD to (7 to 10),
            StreamResolution.QHD to (12 to 18),
            StreamResolution.NATIVE to (12 to 18))
        for((resolution,rates) in expected) {
            assertEquals(rates.first,StreamQualityPreset.defaultBitrate(resolution,30))
            assertEquals(rates.second,StreamQualityPreset.defaultBitrate(resolution,60))
        }
        for(preset in StreamQualityPreset.entries)
            assertEquals(preset.mbps,StreamQualityPreset.defaultBitrate(preset.resolution,preset.fps))
    }
    @Test fun migrateOnlyOldStandardBitrates() {
        for((preset,previous) in StreamQualityPreset.entries.zip(listOf(8,12,16))) {
            val r=preset.resolutionIndex
            val f=preset.fpsIndex
            assertEquals(preset.mbps,StreamQualityPreset.migrateBitrate(r,f,previous,false))
            assertEquals(previous,StreamQualityPreset.migrateBitrate(r,f,previous,true))
            assertEquals(preset.mbps,StreamQualityPreset.migrateBitrate(r,f,preset.mbps,false))
            assertEquals(21,StreamQualityPreset.migrateBitrate(r,f,21,false))
            assertEquals(previous,StreamQualityPreset.migrateBitrate(r,1-f,previous,false))
        }
        assertEquals(16,StreamQualityPreset.migrateBitrate(StreamResolution.QHD.ordinal,0,16,false))
        assertEquals(12,StreamQualityPreset.migrateBitrate(StreamResolution.NATIVE.ordinal,0,14,false))
        assertEquals(14,StreamQualityPreset.migrateBitrate(StreamResolution.NATIVE.ordinal,0,14,true))
        assertEquals(14,StreamQualityPreset.migrateBitrate(StreamResolution.NATIVE.ordinal,1,14,false))
        assertEquals(14,StreamQualityPreset.migrateBitrate(StreamResolution.QHD.ordinal,0,14,false))
    }
    @Test fun fixedQualityAndUiMapping() {
        assertEquals(listOf("Скорость","Баланс","Качество"),StreamQualityPreset.entries.map{it.label})
        assertEquals(listOf(StreamResolution.HD,StreamResolution.FULL_HD,StreamResolution.NATIVE),StreamQualityPreset.entries.map{it.resolution})
        assertEquals(listOf(720,1080,0),StreamQualityPreset.entries.map{it.resolution.shortEdge})
        assertEquals(listOf(60,60,30),StreamQualityPreset.entries.map{it.fps})
        assertEquals(listOf(6,10,12),StreamQualityPreset.entries.map{it.mbps})
        assertEquals(listOf(2,1,0),StreamQualityPreset.entries.map{it.resolutionIndex})
        assertEquals(listOf(1,1,0),StreamQualityPreset.entries.map{it.fpsIndex})
    }
}
