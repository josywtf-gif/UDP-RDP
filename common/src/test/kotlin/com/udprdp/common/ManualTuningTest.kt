package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class ManualTuningTest {
    @Test fun presetsAlwaysUseExistingAutomaticPolicies() {
        for(value in listOf(-1,0,15,24,60,70,90,120)) {
            assertEquals(0,ManualTuning.forPreset(false,value))
            assertEquals(value,ManualTuning.forPreset(true,value))
        }
    }
    @Test fun ratesRespectRequestedFpsAndStep() {
        for(fps in listOf(30,60,90,120))for(value in -1..130) {
            val expected=if(fps==60 && value in 60..120)value else 0
            assertEquals(expected,ManualTuning.rate(value,fps))
        }
    }
    @Test fun malformedOptionsKeepDefaults() {
        assertEquals(23,ManualTuning.qp(23))
        assertEquals(0,ManualTuning.qp(33))
        assertEquals(17,ManualTuning.audioTarget(17))
        assertEquals(0,ManualTuning.audioTarget(41))
        assertEquals(0,ManualTuning.switchMode(1))
        assertEquals(-1,ManualTuning.switchMode(-1))
        assertEquals(-1,ManualTuning.qp(-1))
        assertEquals(24,ManualTuning.qp(24))
    }
    @Test fun vendorQpRequiresExplicitValidRequestAndAdvertisedSupport() {
        for(value in -2..34)for(standard in listOf(false,true))for(vendor in listOf(false,true)) {
            assertEquals(value in 18..32 && !standard && vendor,ManualTuning.useVendorQp(value,standard,vendor))
        }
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
        assertEquals(24,ManualTuning.displayedValue(0,24))
        assertEquals(25,ManualTuning.displayedValue(0,25))
        assertEquals(70,ManualTuning.displayedValue(0,70))
        assertEquals(45,ManualTuning.displayedValue(90,45,false))
        assertEquals(90,ManualTuning.displayedValue(90,45,true))
        assertEquals(-1,ManualTuning.displayedValue(-1,24))
    }
    @Test fun numericArrowsAdvanceExactlyOneAndClamp() {
        for(values in listOf((2..50).toList(),listOf(0)+ManualTuning.rates,listOf(0,-1)+ManualTuning.qpValues,listOf(0)+ManualTuning.audioTargets,(0..30).toList())) {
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
