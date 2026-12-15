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
    @Test fun wifiRangesAlwaysUseSelectedCeilingAndCodecFloor() {
        val p=StreamQualityPreset
        assertEquals(listOf(7,10,14),StreamQualityPreset.entries.map{it.wifiMbps})
        for(upper in 2..50) {
            assertEquals(maxOf(2,upper-2)*1_000_000..upper*1_000_000,p.wifiBitrateRange(upper*1_000_000))
        }
        assertEquals(15_000_000..17_000_000,p.wifiBitrateRange(17_000_000))
        assertEquals(9_000_000..10_000_000,p.wifiBitrateRange(10_000_000,9_000_000))
        assertEquals(10_000_000..10_000_000,p.wifiBitrateRange(10_000_000,10_000_000))
    }
    @Test fun bitratePressureIsSustainedAndRecoverySlow() {
        val p=LinkPressure.Bitrate(8_000_000..10_000_000)
        var current=10_000_000
        fun tick(at:Long,pressure:Boolean,smooth:Boolean=pressure,ready:Boolean=true):Int? {
            val next=p.next(at,ready,pressure,smooth,current)
            if(next!=null)current=next
            return next
        }
        for(at in 0L..1500L step 250)assertNull(tick(at,true))
        for(at in 1750L..3000L step 250)assertNull(tick(at,false))
        for(at in 3250L..5000L step 250)assertNull(tick(at,true))
        assertEquals(9_500_000,tick(5250,true))
        for(at in 5500L..6000L step 250)assertNull(tick(at,true))
        assertEquals(9_000_000,tick(6250,true))
        for(at in 6500L..11000L step 250)tick(at,true)
        assertEquals(8_000_000,current)
        for(at in 11250L..13000L step 250)assertNull(tick(at,false,true))
        for(at in 13250L..23000L step 250)assertNull(tick(at,false))
        assertEquals(8_250_000,tick(23250,false))
        for(at in 23500L..26000L step 250)assertNull(tick(at,false))
        assertEquals(8_500_000,tick(26250,false))
        assertNull(tick(50000,false))
        assertNull(tick(50250,false,ready=false))
        assertNull(tick(50500,true))
    }
    @Test fun sustainedPressureCanReduceDuringReceiverRecoveryButCannotIncrease() {
        val p=LinkPressure.Bitrate(8_000_000..10_000_000)
        var current=10_000_000
        fun tick(at:Long,pressure:Boolean,healthy:Boolean,ready:Boolean=true):Int? {
            val next=p.next(at,ready,pressure,false,current,canIncrease=healthy)
            if(next!=null)current=next
            return next
        }
        // beta.319: pressure held for ~5.8s while ACK gaps and receiver
        // recovery made the old combined ready predicate intermittently false.
        for(at in 0L..1750L step 250)assertNull(tick(at,true,at%1000L==0L))
        assertEquals(9_500_000,tick(2000,true,false))
        for(at in 2250L..2750L step 250)assertNull(tick(at,true,false))
        assertEquals(9_000_000,tick(3000,true,false))
        for(at in 3250L..5750L step 250)tick(at,true,at%1000L==0L)
        assertEquals(8_000_000,current)
        // No upshift even after a long clean period without fresh control.
        for(at in 6000L..20000L step 250)assertNull(tick(at,false,false))
        for(at in 20250L..30000L step 250)assertNull(tick(at,false,true))
        assertEquals(8_250_000,tick(30250,false,true))
        // Actual generation/readiness loss still resets the pressure clock.
        assertNull(tick(30500,true,false,false))
        for(at in 30750L..32500L step 250)assertNull(tick(at,true,false))
        assertEquals(8_000_000,tick(32750,true,false))
    }
    @Test fun frameSizeFeedbackReusesBoundedBitrateSteps() {
        val p=LinkPressure.Bitrate(8_000_000..10_000_000)
        var current=10_000_000
        fun tick(at:Long,ready:Boolean=true):Int? {
            val next=p.next(at,ready,false,false,current)
            if(next!=null)current=next
            return next
        }
        assertNull(tick(0))
        p.observeFrame(100,785185,60,true) // IDR is not a P-frame burst
        p.observeFrame(200,150000,60,false)
        assertNull(tick(250)) // one moderate frame
        p.observeFrame(800,150000,60,false) // outside pair window
        assertNull(tick(1000))
        p.observeFrame(1100,150000,60,false)
        assertEquals(9_500_000,tick(1250))
        p.observeFrame(1300,785185,60,false)
        assertNull(tick(1500));assertNull(tick(1750));assertNull(tick(2000))
        assertEquals(9_000_000,tick(2250))
        for(at in 2500L..4000L step 250)assertNull(tick(at))
        // Same ceiling-based budget after the target was reduced.
        p.observeFrame(4100,785185,60,false)
        assertEquals(8_500_000,tick(4250))
        p.observeFrame(5200,785185,60,false)
        assertEquals(8_000_000,tick(5250))
        p.observeFrame(6250,785185,60,false)
        assertNull(tick(6250));assertEquals(8_000_000,current)
        for(at in 6500L..16250L step 250)assertNull(tick(at))
        assertEquals(8_250_000,tick(16500))
        // No stale burst decisions after loss of generation readiness.
        p.observeFrame(16600,785185,60,false)
        assertNull(tick(16750,false))
        assertNull(tick(17750))
        assertEquals(8_250_000,current)
    }
    @Test fun frameSizeBudgetScalesWithFpsAndSelectedCeiling() {
        for(fps in listOf(30,60))for(mbps in listOf(7,10,14,17,20,50)) {
            val ceiling=mbps*1_000_000
            val p=LinkPressure.Bitrate((ceiling-2_000_000)..ceiling)
            val nominal=(ceiling.toLong()+8L*fps-1)/(8L*fps)
            val threshold=maxOf(128*1024L,nominal*6).toInt()
            val extreme=maxOf(256*1024L,nominal*12).toInt()
            assertNull(p.next(0,true,false,false,ceiling))
            p.observeFrame(100,threshold-1,fps,false)
            p.observeFrame(150,threshold-1,fps,false)
            assertNull(p.next(250,true,false,false,ceiling))
            p.observeFrame(300,threshold,fps,false)
            assertNull(p.next(500,true,false,false,ceiling))
            p.observeFrame(600,threshold,fps,false)
            assertEquals(ceiling-500_000,p.next(750,true,false,false,ceiling))
            val q=LinkPressure.Bitrate((ceiling-2_000_000)..ceiling)
            q.observeFrame(100,extreme,fps,false)
            assertEquals(ceiling-500_000,q.next(250,true,false,false,ceiling))
        }
        val stale=LinkPressure.Bitrate(8_000_000..10_000_000)
        stale.observeFrame(100,785185,60,false)
        assertNull(stale.next(1101,true,false,false,10_000_000))
    }
    @Test fun deliveryEvidenceUsesSameFrameSizeAgeAndSendCost() {
        for(fps in listOf(30,60))for(mbps in listOf(7,10,14,17,50)) {
            val ceiling=mbps*1_000_000
            val nominal=((ceiling.toLong()+8L*fps-1)/(8L*fps)).toInt()
            val period=1_000_000/fps
            val half=period/2
            fun pressure(bytes:Int,age:Int,send:Int,key:Boolean=false)=
                LinkPressure.Bitrate.deliveryPressure(ceiling,fps,bytes,key,age,send)
            assertFalse(pressure(nominal*2,0,half))
            assertFalse(pressure(nominal*2,period,half-1))
            assertFalse(pressure(nominal-1,period,period))
            assertFalse(pressure(nominal*2,period,period,true))
            assertTrue(pressure(nominal*2,period-half,half))
            assertTrue(pressure(nominal*2,0,period))
            assertTrue(pressure(nominal,period,half))
        }
        assertTrue(LinkPressure.Bitrate.deliveryPressure(10_000_000,60,785185,false,5779,31474))
        assertFalse(LinkPressure.Bitrate.deliveryPressure(10_000_000,60,161454,false,0,5000))
    }
    @Test fun deliveryFeedbackSharesCooldownFloorAndExpiry() {
        val p=LinkPressure.Bitrate(8_000_000..10_000_000)
        assertNull(p.next(0,true,false,false,10_000_000))
        p.observeDelivery(250,200)
        assertEquals(9_500_000,p.next(250,true,false,false,10_000_000))
        p.observeDelivery(500,500)
        assertNull(p.next(500,true,false,false,9_500_000))
        assertEquals(9_000_000,p.next(1250,true,false,false,9_500_000))
        p.observeDelivery(2501,1500)
        assertNull(p.next(2501,true,false,false,9_000_000))
        p.observeFrame(2750,785185,60,false)
        p.observeDelivery(2750,1750)
        assertEquals(8_500_000,p.next(2751,true,false,false,9_000_000))
        p.observeDelivery(4000,4000)
        assertEquals(8_000_000,p.next(4000,true,false,false,8_500_000))
        p.observeDelivery(5000,5000)
        assertNull(p.next(5000,true,false,false,8_000_000))
        p.observeDelivery(5250,5250)
        assertNull(p.next(5250,false,false,false,8_000_000))
        assertNull(p.next(5500,true,false,false,8_000_000))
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
