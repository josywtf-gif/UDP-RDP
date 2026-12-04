package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class EncoderFpsPolicyTest {
    private val avc="c2.qti.avc.encoder"
    private val hevc="c2.qti.hevc.encoder"
    private fun mode(fps:Int,mime:String="video/avc")=VideoMode(mime,2344,1080,fps)
    private fun cap(fps:Int,hz:Float?,codec:String=avc,vendor:Boolean=true,async:Boolean=true,mime:String="video/avc")=
        mode(fps,mime).encoderMaxFpsForSource(codec,hz,vendor,async)

    @Test fun measuredAvcModes() {
        assertEquals(70f,cap(60,60f),0f)
        assertEquals(70f,cap(60,59.94f),0f)
        assertEquals(60f,cap(60,120f),0f)
        assertEquals(60f,cap(60,119.88f),0f)
        assertEquals(30f,cap(30,60f),0f)
        assertEquals(30f,cap(30,120f),0f)
    }
    @Test fun measuredHevc120Only() {
        assertEquals(60f,cap(60,120f,hevc,mime="video/hevc"),0f)
        assertEquals(70f,cap(60,60f,hevc,mime="video/hevc"),0f)
        assertEquals(31f,cap(30,120f,hevc,mime="video/hevc"),0f)
    }
    @Test fun sourceRateCandidateUsesExistingMeasuredCap() {
        for((w,h) in listOf(1920 to 1080,2344 to 1080,1080 to 1920)) {
            val m=VideoMode("video/avc",w,h,60)
            assertEquals(60,m.encoderOperatingRateForSource(avc,120f,true,true,90))
            assertEquals(60,m.encoderOperatingRateForSource(avc,119.88f,true,true,90))
            for(hz in listOf(null,Float.NaN,60f,90f,144f))assertEquals(90,m.encoderOperatingRateForSource(avc,hz,true,true,90))
            assertEquals(90,m.encoderOperatingRateForSource(avc,120f,false,true,90))
            assertEquals(90,m.encoderOperatingRateForSource(avc,120f,true,false,90))
            assertEquals(90,m.encoderOperatingRateForSource("c2.mtk.avc.encoder",120f,true,true,90))
            for(rate in listOf(0,60,120))assertEquals(rate,m.encoderOperatingRateForSource(avc,120f,true,true,rate))
        }
    }
    @Test fun sourceRateOtherModesKeepTheirRate() {
        assertEquals(90,VideoMode("video/hevc",1920,1080,60).encoderOperatingRateForSource(hevc,120f,true,true,90))
        assertEquals(90,VideoMode("video/avc",1280,720,60).encoderOperatingRateForSource(avc,120f,true,true,90))
        assertEquals(45,mode(30).encoderOperatingRateForSource(avc,120f,true,true,45))
        assertEquals(90,mode(90).encoderOperatingRateForSource(avc,120f,true,true,90))
        assertEquals(180,mode(120).encoderOperatingRateForSource(avc,120f,true,true,180))
    }
    @Test fun unverifiedRefreshAndCodecKeepBaseline() {
        for(hz in listOf(null,Float.NaN,Float.POSITIVE_INFINITY,0f,90f,144f,118f,122f)) {
            assertEquals(70f,cap(60,hz),0f)
            assertEquals(31f,cap(30,hz),0f)
        }
        for(codec in listOf("c2.exynos.avc.encoder","c2.mtk.avc.encoder","OMX.qcom.video.encoder.avc","c2.android.avc.encoder","")) {
            assertEquals(70f,cap(60,120f,codec),0f)
            assertEquals(31f,cap(30,120f,codec),0f)
        }
        assertEquals(70f,cap(60,120f,vendor=false),0f)
        assertEquals(31f,cap(30,120f,async=false),0f)
        assertEquals(91f,cap(90,120f),0f)
        assertEquals(121f,cap(120,120f),0f)
        assertEquals(70f,cap(60,120f,hevc),0f)
    }
}
