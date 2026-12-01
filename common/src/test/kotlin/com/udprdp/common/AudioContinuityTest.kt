package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class AudioContinuityTest {
    @Test fun reorderAndExpireWithoutDuplicateDelivery() {
        val delivered=mutableListOf<Int>();val gaps=mutableListOf<Int>()
        val r=AudioReorderBuffer(960,{b,o,_->delivered.add(b[o].toInt())},{gaps.add(it)})
        fun packet(seq:Int,now:Long)=r.offer(seq,byteArrayOf(seq.toByte(),0,0,0),0,4,now,1440)
        packet(1,1);assertEquals(AudioReorderBuffer.Result.HELD,packet(3,2))
        packet(2,3);assertEquals(listOf(1,2,3),delivered);assertTrue(gaps.isEmpty())
        assertEquals(AudioReorderBuffer.Result.LATE,packet(2,4))
        packet(5,5);r.expire(5_000_005)
        assertEquals(listOf(1,2,3,5),delivered);assertEquals(listOf(1),gaps)
        assertEquals(0,r.pendingFrames)
    }
    @Test fun noHeadroomDoesNotWait() {
        val delivered=mutableListOf<Int>();val gaps=mutableListOf<Int>()
        val r=AudioReorderBuffer(960,{b,o,_->delivered.add(b[o].toInt())},{gaps.add(it)})
        r.offer(1,byteArrayOf(1,0,0,0),0,4,1,0)
        r.offer(3,byteArrayOf(3,0,0,0),0,4,2,0)
        assertEquals(listOf(1,3),delivered);assertEquals(listOf(1),gaps)
    }
    @Test fun fadePreservesStereoAndEndsAtOriginalSample() {
        val data=ByteArray(48*4)
        AudioPcmFade.blend(data,0,data.size,12000,-12000)
        assertEquals(11750,AudioPcmFade.sample(data,0))
        assertEquals(-11750,AudioPcmFade.sample(data,2))
        assertEquals(0,AudioPcmFade.sample(data,data.size-4))
    }
    @Test fun sustainedDriftOnly() {
        val g=AudioDriftGovernor()
        repeat(99){g.sample(1300)}
        assertEquals(48048,g.sample(1300))
        repeat(1000){g.sample(1300)}
        assertTrue(g.sample(1300)==null)
    }
}
