package com.udprdp.calibration
import com.udprdp.common.VideoMode
import org.junit.Assert.*
import org.junit.Test

class ProfileSelectorTest {
    private val high=VideoMode("video/avc",1440,648,60)
    private val low=VideoMode("video/avc",720,324,60)
    private val film=high.copy(fps=30)
    @Test fun prefersSixtyFpsWhenBandwidthLimited() {
        val result=ProfileSelector.select(listOf(high,low,film),high,14_000_000,4_000_000,true)
        assertEquals(low,result.mode)
        assertTrue(result.bitrate<=4_000_000)
    }
    @Test fun manualNeverSilentlyReducesBitrate() {
        assertThrows(IllegalArgumentException::class.java) {
            ProfileSelector.select(listOf(high),high,12_000_000,8_000_000,false)
        }
        assertEquals(12_000_000,ProfileSelector.select(listOf(high),high,12_000_000,15_000_000,false).bitrate)
    }
    @Test fun stopsAtFirstUnstableStepAndReservesHeadroom() {
        val good=StageResult(20_000_000,36,2,5000,10000,5000,0,0,5)
        val bad=good.copy(rate=30_000_000,received=30)
        val result=CalibrationResult(5000,listOf(good,bad,good.copy(rate=40_000_000)))
        assertEquals(20_000_000,result.stablePayloadRate)
        assertEquals(13_000_000,result.videoBudget)
        assertFalse(good.copy(keys=1).stable(5000))
        assertFalse(good.copy(pingCount=1).stable(5000))
    }
}
