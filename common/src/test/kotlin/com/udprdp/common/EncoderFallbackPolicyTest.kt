package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test
import com.udprdp.common.EncoderFallbackPolicy.Step

class EncoderFallbackPolicyTest {
    @Test fun staticRepeatHintOnlyChangesNativeWifi30And60() {
        val p=EncoderFallbackPolicy
        assertEquals(16667L,p.staticRepeatUs("native",false,60))
        assertEquals(33333L,p.staticRepeatUs("native",false,30))
        for(fps in listOf(30,60,90,120))for(transport in listOf(null,"native","native_smooth","tcp","legacy")) {
            assertEquals(0L,p.staticRepeatUs(transport,true,fps))
            if(transport!="native" || fps !in listOf(30,60))assertEquals(0L,p.staticRepeatUs(transport,false,fps))
        }
    }
    @Test fun onDemandGopAppendsWithoutChangingExistingPresetIndices() {
        val p=EncoderFallbackPolicy
        listOf(.5f,1f,2f,5f,10f,20f,30f,60f,-1f).forEachIndexed { index,seconds ->
            assertEquals(seconds,p.keyIntervalForSelection(index),0f)
        }
        assertEquals(10f,p.keyIntervalForSelection(-1),0f)
        assertEquals(10f,p.keyIntervalForSelection(9),0f)
    }
    @Test fun defaultGopIsOnDemandAndSavedManualSelectionsStayValid() {
        val p=EncoderFallbackPolicy
        val default=p.DEFAULT_KEY_INTERVAL_SELECTION
        assertEquals(8,default)
        assertEquals(-1f,p.keyIntervalForSelection(default),0f)
        for(resolution in StreamResolution.entries)for(fps in StreamQualityPreset.streamFps) {
            assertEquals(-1f,p.keyIntervalForSelection(ManualTuning.forPreset(false,4,default)),0f)
            assertEquals(-1f,p.keyIntervalForSelection(ManualTuning.forPreset(true,default,default)),0f)
            for(saved in 0..8)assertEquals(saved,ManualTuning.forPreset(true,saved,default))
        }
        assertEquals(10f,p.keyInterval(p.keyIntervalForSelection(default),true),0f)
    }
    @Test fun onDemandGopFallbackDoesNotAffectPeriodicIntervals() {
        val p=EncoderFallbackPolicy
        assertEquals(-1f,p.keyInterval(-1f,false),0f)
        assertEquals(10f,p.keyInterval(-1f,true),0f)
        for(seconds in listOf(.5f,1f,2f,5f,10f,20f,30f,60f)) {
            assertEquals(seconds,p.keyInterval(seconds,false),0f)
            assertEquals(seconds,p.keyInterval(seconds,true),0f)
        }
    }
    @Test fun pMin24ScopeCoversAllFixedProfilesAndExcludesUnverifiedCodecs() {
        val p=EncoderFallbackPolicy
        for(resolution in StreamResolution.entries)for(fps in StreamQualityPreset.streamFps) {
            assertTrue("${resolution.name}/$fps",p.pMin24Eligible("c2.qti.avc.encoder","video/avc",fps,31,true))
            assertTrue(p.pMin24Eligible("c2.qti.avc.encoder","video/avc",fps,37,true))
            assertFalse(p.pMin24Eligible("c2.qti.avc.encoder","video/avc",fps,30,true))
            assertFalse(p.pMin24Eligible("c2.qti.avc.encoder","video/avc",fps,37,false))
            assertFalse(p.pMin24Eligible("c2.qti.hevc.encoder","video/hevc",fps,37,true))
            assertFalse(p.pMin24Eligible("c2.mtk.avc.encoder","video/avc",fps,37,true))
            assertFalse(p.pMin24Eligible("c2.android.avc.encoder","video/avc",fps,37,true))
            assertFalse(p.pMin24Eligible("c2.qti.avc.encoder","video/hevc",fps,37,true))
        }
        assertFalse(p.pMin24Eligible("c2.qti.avc.encoder","video/avc",120,37,true))
    }
    @Test fun measuredScopeOnly() {
        val p=EncoderFallbackPolicy
        assertTrue(p.preserveVendor("c2.qti.avc.encoder","video/avc",1080,60,60f))
        assertTrue(p.preserveVendor("c2.qti.avc.encoder","video/avc",1080,60,59.94f))
        for(hz in listOf(null,Float.NaN,90f,120f))assertFalse(p.preserveVendor("c2.qti.avc.encoder","video/avc",1080,60,hz))
        assertFalse(p.preserveVendor("c2.qti.hevc.encoder","video/hevc",1080,60,60f))
        assertFalse(p.preserveVendor("c2.qti.avc.encoder","video/avc",720,60,60f))
        assertFalse(p.preserveVendor("c2.qti.avc.encoder","video/avc",1080,30,60f))
        assertFalse(p.preserveVendor("c2.mtk.avc.encoder","video/avc",1080,60,60f))
    }
    @Test fun measuredFallbackIsBoundedAndPreservesVendorFirst() {
        val p=EncoderFallbackPolicy
        assertEquals(Step.REDUCE_RATE_QP,p.next(true,true,true,true,false))
        assertEquals(Step.SYNC,p.next(true,true,false,true,false))
        assertEquals(Step.WITHOUT_VENDOR,p.next(true,true,false,false,false))
        assertEquals(Step.REDUCE_FORMAT,p.next(true,false,false,false,false))
        assertEquals(Step.FAIL,p.next(true,false,false,false,true))
        assertEquals(Step.SYNC,p.next(true,false,false,true,false))
    }
    @Test fun allOtherConfigurationsRetainOriginalOrder() {
        val p=EncoderFallbackPolicy
        for(vendor in listOf(false,true))for(optional in listOf(false,true))for(async in listOf(false,true))for(reduced in listOf(false,true)) {
            val original=when {
                vendor->Step.WITHOUT_VENDOR
                optional->Step.REDUCE_RATE_QP
                async->Step.SYNC
                !reduced->Step.REDUCE_FORMAT
                else->Step.FAIL
            }
            assertEquals(original,p.next(false,vendor,optional,async,reduced))
        }
    }
    @Test fun noPictureChangesOneVariableInMeasuredScope() {
        val p=EncoderFallbackPolicy
        assertFalse(p.disableVendorOnNoPicture(true,true,true))
        assertTrue(p.disableVendorOnNoPicture(true,true,false))
        assertTrue(p.disableVendorOnNoPicture(true,false,true))
        assertTrue(p.disableVendorOnNoPicture(false,true,true))
    }
}
