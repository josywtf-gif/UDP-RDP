package com.udprdp.common
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test
class NalContinuityTest {
    @Test fun recoveryKeepsUnknownFramingAndDistinguishesCraFromIdr(){
        val config=byteArrayOf(0,0,1,64,1,0,0,1,66,1,0,0,1,68,1)
        fun checkKey(header:Byte)=NalContinuity.inspectKey("video/hevc",ByteBuffer.wrap(byteArrayOf(0,0,1,header,1)),config)
        assertEquals(NalContinuity.Key.CLOSED_IDR,checkKey(38))
        assertEquals(NalContinuity.Key.OTHER,checkKey(42))
        assertEquals(NalContinuity.Key.INVALID,checkKey(2))
        assertEquals(NalContinuity.Key.OTHER,NalContinuity.inspectKey("video/avc",ByteBuffer.wrap(byteArrayOf(4,5,6)),byteArrayOf()))
    }
    @Test fun recognizesAvcIdrAndRejectsDelta(){
        val idr=ByteBuffer.wrap(byteArrayOf(0,0,0,1,0x65,1))
        assertEquals(NalContinuity.Result.VALID,NalContinuity.randomAccess("video/avc",idr))
        assertEquals(NalContinuity.Result.INVALID,NalContinuity.randomAccess("video/avc",ByteBuffer.wrap(byteArrayOf(0,0,1,0x41,1))))
        assertTrue(NalContinuity.usable("video/avc",idr,byteArrayOf(0,0,1,0x67,1,0,0,1,0x68,1)))
        assertFalse(NalContinuity.usable("video/avc",idr,byteArrayOf()))
    }
    @Test fun recognizesHevcIrapAndUnknownFraming(){
        assertEquals(NalContinuity.Result.VALID,NalContinuity.randomAccess("video/hevc",ByteBuffer.wrap(byteArrayOf(0,0,0,2,0x26,1))))
        assertEquals(NalContinuity.Result.UNKNOWN,NalContinuity.randomAccess("video/avc",ByteBuffer.wrap(byteArrayOf(4,5,6))))
    }
}
