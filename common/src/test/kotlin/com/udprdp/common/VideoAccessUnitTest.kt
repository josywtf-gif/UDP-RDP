package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class VideoAccessUnitTest {
    @Test fun keyPartsShareDirectPictureStorage(){
        val pool=VideoBufferPool()
        val lease=pool.acquire(10)
        lease.buffer.putInt(2).put(byteArrayOf(1,2,3,4,5,6)).flip()
        val au=VideoAccessUnit(1,Wire.KEY,10,20,lease.buffer,lease)
        val parts=au.keyParts()!!
        assertArrayEquals(byteArrayOf(1,2),parts.config)
        assertTrue(parts.picture.isDirect)
        assertEquals(4,parts.picture.remaining())
        assertEquals(3,parts.picture.get(0).toInt())
        assertEquals(0,lease.buffer.position())
        au.close();au.close()
        val next=pool.acquire(10)
        assertSame(lease.buffer,next.buffer);next.close()
    }
    @Test fun rejectsTruncatedOrEmptyKeyPictures(){
        for(size in listOf(-1,1,100)){
            val b=ByteBuffer.allocate(5).putInt(size).put(7.toByte()).apply{flip()}
            val au=VideoAccessUnit(1,Wire.KEY,0,0,b)
            assertNull(au.keyParts())
        }
    }
    @Test fun legacyAdapterPreservesPayloadAndTiming(){
        val frame=Frame(7,Wire.KEY,byteArrayOf(8,9),123,42)
        val au=VideoAccessUnit.legacy(frame)
        assertEquals(7,au.id);assertEquals(123L,au.ptsUs);assertEquals(42,au.encodeUs)
        assertEquals(8,au.data.get().toInt());au.close()
    }
}
