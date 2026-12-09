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
        assertEquals(6,StreamQualityPreset.forResolution(StreamResolution.HD).mbps)
        assertEquals(10,StreamQualityPreset.forResolution(StreamResolution.FULL_HD).mbps)
        assertEquals(14,StreamQualityPreset.forResolution(StreamResolution.QHD).mbps)
        assertEquals(14,StreamQualityPreset.forResolution(StreamResolution.NATIVE).mbps)
    }
    @Test fun migrateOnlyOldStandardBitrates() {
        for((preset,previous) in StreamQualityPreset.entries.filter { it!=StreamQualityPreset.AUTO }.zip(listOf(8,12,16))) {
            val r=preset.resolutionIndex
            val f=preset.fpsIndex
            assertEquals(preset.mbps,StreamQualityPreset.migrateBitrate(r,f,previous,false))
            assertEquals(previous,StreamQualityPreset.migrateBitrate(r,f,previous,true))
            assertEquals(preset.mbps,StreamQualityPreset.migrateBitrate(r,f,preset.mbps,false))
            assertEquals(21,StreamQualityPreset.migrateBitrate(r,f,21,false))
            assertEquals(previous,StreamQualityPreset.migrateBitrate(r,1-f,previous,false))
        }
        assertEquals(16,StreamQualityPreset.migrateBitrate(StreamResolution.QHD.ordinal,0,16,false))
    }
    @Test fun autoRequiresExplicitSelectionAndNeverReplacesBalanceDefaults() {
        val p=StreamQualityPreset.BALANCE
        assertEquals(p,StreamQualityPreset.restore(p.resolutionIndex,p.fpsIndex,p.mbps,false,false))
        assertEquals(StreamQualityPreset.AUTO,StreamQualityPreset.restore(p.resolutionIndex,p.fpsIndex,p.mbps,false,true))
        assertNull(StreamQualityPreset.restore(p.resolutionIndex,p.fpsIndex,p.mbps,true,true))
        assertEquals(p,StreamQualityPreset.forResolution(StreamResolution.FULL_HD))
        assertEquals(10,StreamQualityPreset.migrateBitrate(p.resolutionIndex,p.fpsIndex,12,false))
        val speed=StreamQualityPreset.SPEED
        assertEquals(speed,StreamQualityPreset.restore(speed.resolutionIndex,speed.fpsIndex,speed.mbps,false,true))
    }
    @Test fun fixedQualityAndUiMapping() {
        assertEquals(listOf("Авто","Скорость","Баланс","Качество"),StreamQualityPreset.entries.map{it.label})
        assertEquals(listOf(StreamResolution.FULL_HD,StreamResolution.HD,StreamResolution.FULL_HD,StreamResolution.NATIVE),StreamQualityPreset.entries.map{it.resolution})
        assertEquals(listOf(1080,720,1080,0),StreamQualityPreset.entries.map{it.resolution.shortEdge})
        assertEquals(listOf(60,60,60,30),StreamQualityPreset.entries.map{it.fps})
        assertEquals(listOf(10,6,10,14),StreamQualityPreset.entries.map{it.mbps})
        assertEquals(listOf(1,2,1,0),StreamQualityPreset.entries.map{it.resolutionIndex})
        assertEquals(listOf(1,1,1,0),StreamQualityPreset.entries.map{it.fpsIndex})
    }
}
