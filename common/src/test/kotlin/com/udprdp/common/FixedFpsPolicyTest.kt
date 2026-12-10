package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class FixedFpsPolicyTest {
    @Test fun independentModesRetainBaseline() {
        val a=FixedFpsPolicy.FPS30;val b=FixedFpsPolicy.FPS60
        assertNotSame(a,b);assertNotSame(a.budget,b.budget)
        assertNotSame(a.codec,b.codec);assertNotSame(a.presentation,b.presentation);assertNotSame(a.idr,b.idr)
        assertNull(FixedFpsPolicy.forFps(90))
        for(fps in listOf(24,30,60,90,120)) {
            val period=1_000_000_000L/fps
            for(waitMs in listOf(12,14,15,17,30)) {
                val budget=PipelineBudget(fps,waitMs*1_000_000L)
                assertEquals((period*2).coerceIn(20_000_000L,45_000_000L),budget.sendQueueNs)
                assertEquals((period*4).coerceIn(40_000_000L,120_000_000L),budget.keyQueueNs)
                assertEquals((period*3).coerceIn(25_000_000L,50_000_000L),budget.decodeQueueNs)
                assertEquals((period*7).coerceIn(100_000_000L,180_000_000L),budget.deltaAgeNs)
                assertEquals(8,budget.recoveryQueueCapacity)
                assertEquals(180_000_000L,budget.recoveryWindowNs)
                val maxPace=minOf(FramePacer.waitLimitNs(fps,waitMs*1_000_000L),
                    (if(waitMs>17)period*2 else period)+333_334L)
                for(age in listOf(-1L,0L,50000L,100000L))for(local in listOf(0L,10_000_000L,60_000_000L)) {
                    val total=(period*4).coerceIn(55_000_000L,100_000_000L)
                    val expected=minOf(maxPace,(budget.decodeQueueNs-local).coerceAtLeast(0L),
                        if(age<0)Long.MAX_VALUE else (total-age*1000).coerceAtLeast(0L))
                    assertEquals(expected,budget.pacingBudget(age,local))
                }
            }
            for(gaming in listOf(false,true))for(usb in listOf(false,true))for(request in listOf(0,12,15,30,31)) {
                val expected=if(request in 1..30)request else if(usb)12 else if(gaming&&fps==60)14 else 17
                assertEquals(expected,FramePacer.resolveWaitMs(request,fps,gaming,usb))
            }
            assertEquals(if(fps==60)70f else fps+1f,VideoMode("video/avc",1920,1080,fps).encoderMaxFps,0f)
            for(headroom in listOf(false,true))for(low in listOf(false,true))
                assertEquals(if(headroom)fps*2 else if(low)fps*3/2 else fps,ManualTuning.preferredOperatingRate(fps,headroom,low))
        }
        assertEquals(4,a.presentation.queueCapacity);assertEquals(6,b.presentation.queueCapacity)
        assertEquals(24,a.codec.qpMin);assertEquals(24,b.codec.qpMin)
    }
    @Test fun udpIdrModeSelectionRetainsExistingRecovery() {
        for(t in listOf(FixedFpsPolicy.FPS30.idr,FixedFpsPolicy.FPS60.idr))
            for(now in listOf(1000L,1160L,1350L,1450L,1600L,1750L,2000L))
                for(pressure in listOf(false,true))for(local in listOf(false,true)) {
                    assertEquals(SyncRequestPolicy.nativeRecoveryReady(now,1000,1100,false,pressure,local),
                        SyncRequestPolicy.nativeRecoveryReady(now,1000,1100,false,pressure,local,t))
                    assertEquals(SyncRequestPolicy.allowed(now,1000,1100,local,false,true,true,pressure),
                        SyncRequestPolicy.allowed(now,1000,1100,local,false,true,true,pressure,t))
                }
    }
}
