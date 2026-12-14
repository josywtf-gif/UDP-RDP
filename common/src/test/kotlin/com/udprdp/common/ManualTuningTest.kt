package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class ManualTuningTest {
    @Test fun customProfileKeysIsolateAllResolutionFpsPairs() {
        val profiles=StreamResolution.entries.flatMap { res ->
            StreamQualityPreset.streamFps.indices.map { ManualTuning.profile(res.ordinal,it) }
        }
        assertEquals(8,profiles.size)
        assertEquals(8,profiles.map { it.key("custom_tv_pacer_wait_ms") }.toSet().size)
        val settings=listOf("bitrate_v3","codec","custom_tv_pacer_wait_ms","custom_vendor_latency","custom_audio_target","low","custom_encoder_cap_v2","custom_encoder_rate_v2")
        val stored=mutableMapOf<String,Int>()
        profiles.forEachIndexed { index,profile ->
            assertEquals(profile,ManualTuning.profile(profile.resolutionIndex,profile.fpsIndex))
            settings.forEach { stored[profile.key(it)]=index+1 }
        }
        val reset=ManualTuning.profile(StreamResolution.HD.ordinal,0)
        settings.forEach { stored[reset.key(it)]=0 }
        profiles.forEachIndexed { index,profile ->
            settings.forEach { assertEquals(if(profile==reset)0 else index+1,stored.getValue(profile.key(it))) }
        }
        assertEquals(30,reset.fps)
        assertEquals(StreamResolution.HD,reset.resolution)
        assertFalse(ManualTuning.isProfileSetting("resolution"))
        assertFalse(ManualTuning.isProfileSetting("fps"))
        settings.forEach { assertTrue(ManualTuning.isProfileSetting(it)) }
        assertEquals(60,ManualTuning.profile(StreamResolution.FULL_HD.ordinal,99).fps)
    }
    @Test fun presetsAlwaysUseExistingAutomaticPolicies() {
        for(value in listOf(-1,0,15,24,60,70,90,120)) {
            assertEquals(0,ManualTuning.forPreset(false,value))
            assertEquals(value,ManualTuning.forPreset(true,value))
        }
    }
    @Test fun everyStandardPresetIgnoresManualControlValues() {
        for(preset in StreamQualityPreset.entries) {
            // Spinner indices (codec, transport, CBR, IDR), switches (0/1)
            // and automatic numeric settings all share the same selection rule.
            for(default in listOf(0,1,4)) for(manual in listOf(0,1,4,7,90,-1)) {
                assertEquals(preset.label,default,ManualTuning.forPreset(false,manual,default))
                assertEquals(preset.label,manual,ManualTuning.forPreset(true,manual,default))
            }
        }
    }
    @Test fun ratesRespectRequestedFpsAndStep() {
        for(fps in listOf(30,60,90,120))for(value in -1..130) {
            val expected=if(fps in listOf(30,60) && value in fps..120)value else 0
            assertEquals(expected,ManualTuning.rate(value,fps))
        }
    }
    @Test fun fixedEncoderDefaultsAndIndependentProfileReset() {
        val profiles=StreamResolution.entries.flatMap { res ->
            StreamQualityPreset.streamFps.indices.map { ManualTuning.profile(res.ordinal,it) }
        }
        val cap="custom_encoder_cap_v2";val rate="custom_encoder_rate_v2"
        val saved=mutableMapOf<String,Int>()
        profiles.forEach { p ->
            assertEquals(if(p.fps==30)31 else 70,ManualTuning.defaultEncoderCap(p.fps))
            assertEquals(if(p.fps==30)45 else 90,ManualTuning.defaultEncoderRate(p.fps))
            saved[p.key(cap)]=p.fps
            saved[p.key(rate)]=p.fps+5
        }
        val selected=profiles.first { it.resolution==StreamResolution.FULL_HD && it.fps==60 }
        saved[selected.key(cap)]=ManualTuning.defaultEncoderCap(selected.fps)
        saved[selected.key(rate)]=ManualTuning.defaultEncoderRate(selected.fps)
        profiles.forEach { p ->
            assertEquals(if(p==selected)70 else p.fps,saved.getValue(p.key(cap)))
            assertEquals(if(p==selected)90 else p.fps+5,saved.getValue(p.key(rate)))
        }
        assertEquals(0,ManualTuning.forPreset(false,70))
        assertEquals(0,ManualTuning.forPreset(false,90))
        assertEquals(60,ManualTuning.stepValue(ManualTuning.rates.filter { it>=60 },60,70,-1))
    }
    @Test fun deltaPacingTargetsRespectBoundsAndAutoReferences() {
        for(value in -1..130)assertEquals(if(value in 12..120)value else 0,ManualTuning.deltaPacing(value))
        assertEquals(30,ManualTuning.deltaPacingReference(10,false))
        assertEquals(50,ManualTuning.deltaPacingReference(10,true))
        assertEquals(18,ManualTuning.deltaPacingReference(6,false))
        assertEquals(30,ManualTuning.deltaPacingReference(6,true))
        assertEquals(60,ManualTuning.deltaPacingReference(14,true))
        assertEquals(100,ManualTuning.deltaPacingReference(50,true))
        assertEquals(51,ManualTuning.stepValue(listOf(0)+ManualTuning.deltaPacingRates,0,50,1))
        assertEquals(0,ManualTuning.forPreset(false,55))
    }
    @Test fun malformedOptionsKeepDefaults() {
        assertEquals(17,ManualTuning.audioTarget(17))
        assertEquals(0,ManualTuning.audioTarget(41))
        assertEquals(0,ManualTuning.switchMode(1))
        assertEquals(-1,ManualTuning.switchMode(-1))
    }
    @Test fun autoDisplayUsesNumericDefaultWithoutConvertingRequestToManual() {
        for(fps in listOf(30,60))for(gaming in listOf(false,true)) {
            val auto=ManualTuning.AUTO
            val nominal=FramePacer.resolveWaitMs(auto,fps,gaming)
            val scale=(1..FramePacer.MAX_WAIT_MS).toList()
            val shown=ManualTuning.displayedValue(auto,nominal)
            assertEquals(nominal-1,scale.indexOf(shown))
            assertEquals(0,ManualTuning.forPreset(true,auto))
            assertEquals(0,ManualTuning.forPreset(false,shown))
        }
        assertEquals(25,ManualTuning.displayedValue(0,25))
        assertEquals(70,ManualTuning.displayedValue(0,70))
        assertEquals(45,ManualTuning.displayedValue(90,45,false))
        assertEquals(90,ManualTuning.displayedValue(90,45,true))
    }
    @Test fun numericArrowsAdvanceExactlyOneAndClamp() {
        for(values in listOf((2..50).toList(),listOf(0)+ManualTuning.rates,listOf(0)+ManualTuning.audioTargets,(0..30).toList())) {
            val positive=values.filter{it>0}
            for(value in positive) {
                assertEquals((value+1).coerceAtMost(positive.last()),ManualTuning.stepValue(values,value,positive.first(),1))
                assertEquals((value-1).coerceAtLeast(positive.first()),ManualTuning.stepValue(values,value,positive.first(),-1))
            }
        }
        assertEquals(71,ManualTuning.stepValue(listOf(0)+ManualTuning.rates,0,70,1))
        assertEquals(69,ManualTuning.stepValue(listOf(0)+ManualTuning.rates,0,70,-1))
        assertEquals(90,ManualTuning.preferredOperatingRate(60,false,true))
        assertEquals(60,ManualTuning.preferredOperatingRate(60,false,false))
    }
    @Test fun audioFloorRespectsOriginalMaximumAndAdaptsBack() {
        assertEquals(1200,AudioPlayoutBudget().targetFrames)
        for(ms in ManualTuning.audioTargets) {
            val b=AudioPlayoutBudget(ms)
            assertEquals(ms*48,b.targetFrames)
            repeat(10){b.update(it*1000L,true)}
            assertEquals(AudioPlayoutBudget.MAX_TARGET,b.targetFrames)
            repeat(12){b.update(30000L+it*5000L,false)}
            assertEquals(ms*48,b.targetFrames)
            assertTrue(b.totalFrames<=AudioPlayoutBudget.MAX_FRAMES)
        }
    }
}
