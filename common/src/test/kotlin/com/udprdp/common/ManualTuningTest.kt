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
            val expected=if(fps>=60 && value>=fps && value in 60..120 && value%5==0)value else 0
            assertEquals(expected,ManualTuning.rate(value,fps))
        }
    }
    @Test fun malformedOptionsKeepDefaults() {
        assertEquals(0,ManualTuning.qp(23))
        assertEquals(0,ManualTuning.audioTarget(17))
        assertEquals(0,ManualTuning.switchMode(1))
        assertEquals(-1,ManualTuning.switchMode(-1))
        assertEquals(-1,ManualTuning.qp(-1))
        assertEquals(24,ManualTuning.qp(24))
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
