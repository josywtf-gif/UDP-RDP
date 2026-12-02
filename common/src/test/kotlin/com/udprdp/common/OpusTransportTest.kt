package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class OpusTransportTest {
    @Test fun compressedPacketsAreReorderedBeforeDecode() {
        val q=AudioJitterBuffer(3360)
        val out=ByteArray(AudioJitterBuffer.BYTES)
        val a=ByteArray(OpusPacket.BYTES){1}
        val b=ByteArray(OpusPacket.BYTES){2}
        val c=ByteArray(OpusPacket.BYTES){3}
        q.offer(10,a,0,1,1,a.size)
        q.offer(12,c,0,3,3,c.size)
        q.offer(11,b,0,2,4,b.size)
        for(p in listOf(a,b,c)){
            assertEquals(OpusPacket.BYTES,q.take(out,5,0))
            assertArrayEquals(p,out.copyOf(p.size))
        }
        assertEquals(0,q.frames)
    }
    @Test fun opusFecRepairsCompressedPayloadWithoutPcmPadding() {
        val s=AudioPacketFec.Sender(OpusPacket.BYTES)
        val r=AudioPacketFec.Receiver(OpusPacket.BYTES)
        val packets=Array(4){i->ByteArray(OpusPacket.BYTES){j->(i*31+j).toByte()}}
        for(i in 0..3){
            assertEquals(i==3,s.add(i,packets[i]))
            if(i!=1)assertNull(r.data(i,packets[i],0,i.toLong()+1))
        }
        val repair=checkNotNull(r.parity(0,s.parity,0,8))
        assertEquals(1,repair.id)
        assertArrayEquals(packets[1],repair.pcm)
    }
    @Test fun primingDoesNotDeadlockOnMissingSecondPacket() {
        val q=AudioJitterBuffer(3360)
        val data=ByteArray(AudioJitterBuffer.BYTES)
        q.offer(5,data,0,0,1)
        assertEquals(data.size,q.take(data,2,1200,priming=true))
        q.offer(7,data,0,0,3)
        assertEquals(AudioJitterBuffer.WAIT,q.take(data,5_000_000,1200,priming=true))
        assertEquals(AudioJitterBuffer.GAP,q.take(data,15_000_000,1200,priming=true))
        assertEquals(data.size,q.take(data,15_000_001,1200,priming=true))
    }
}
