package com.udprdp.common

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class PlaybackStabilityTest {
    private fun packet(id:Int)=ByteArray(AudioPacketFec.BYTES){i->(id*31+i*7+i/11).toByte()}
    @Test fun parityRecoversEverySingleLossIncludingWrapAndParityFirst(){
        for(base in listOf(0,Int.MAX_VALUE-3,Int.MIN_VALUE,-4)){
            val tx=AudioPacketFec.Sender()
            repeat(4){i->assertEquals(i==3,tx.add(base+i,packet(base+i)))}
            assertEquals(base,tx.groupBase)
            for(missing in 0..3){
                val rx=AudioPacketFec.Receiver()
                assertNull(rx.parity(base,tx.parity,0,1))
                assertNull(rx.parity(base,tx.parity,0,2))
                var repair:AudioPacketFec.Repair?=null
                for(i in listOf(3,0,2,1))if(i!=missing){
                    val candidate=rx.data(base+i,packet(base+i),0,3L+i)
                    if(candidate!=null)repair=candidate
                }
                val result=requireNotNull(repair)
                assertEquals(base+missing,result.id)
                assertArrayEquals(packet(base+missing),result.pcm)
                assertNull(rx.data(base+missing,packet(base+missing),0,10))
            }
        }
    }
    @Test fun parityAfterDataRepairsOnlyOneLossAndRejectsOldBlocks(){
        val tx=AudioPacketFec.Sender();repeat(4){tx.add(4+it,packet(4+it))}
        val rx=AudioPacketFec.Receiver()
        assertNull(rx.data(4,packet(4),0,1))
        assertNull(rx.data(6,packet(6),0,2))
        assertNull(rx.parity(4,tx.parity,0,3))
        val r=requireNotNull(rx.data(7,packet(7),0,4))
        assertEquals(5,r.id);assertArrayEquals(packet(5),r.pcm)
        assertNull(rx.parity(5,tx.parity,0,5))
        val expired=AudioPacketFec.Receiver()
        for(i in 4..6)expired.data(i,packet(i),0,1L+i)
        assertNull(expired.parity(4,tx.parity,0,81_000_000L))
        tx.reset()
        assertFalse(tx.add(9,packet(9)));assertFalse(tx.add(10,packet(10)));assertFalse(tx.add(11,packet(11)))
    }
    @Test fun repairedPacketCanFillTheJitterBufferWithoutAPlayoutDelay(){
        val tx=AudioPacketFec.Sender();repeat(4){tx.add(it,packet(it))}
        val rx=AudioPacketFec.Receiver();val q=AudioJitterBuffer()
        for(id in listOf(0,2,3)){
            q.offer(id,packet(id),0,id*5_000_000L+1,1L+id)
            rx.data(id,packet(id),0,1L+id)
        }
        val repair=requireNotNull(rx.parity(0,tx.parity,0,5))
        assertEquals(AudioJitterBuffer.Offer.ACCEPTED,q.offer(repair.id,repair.pcm,0,0,5))
        val out=ByteArray(960)
        repeat(4){i->assertEquals(960,q.take(out,10L+i,0));assertArrayEquals(packet(i),out)}
        assertEquals(0,q.takeMissing())
    }
    @Test fun existingSilenceCoversDiscoveredGapAndLongOutageIsBounded(){
        val q=AudioJitterBuffer();val out=ByteArray(960)
        q.offer(1,packet(1),0,1,1);q.take(out,2,960)
        q.noteStarvation();q.noteStarvation()
        q.offer(4,packet(4),0,4,4)
        assertEquals(960,q.take(out,5,0));assertArrayEquals(packet(4),out)
        assertEquals(2,q.takeMissing())
        q.offer(10,packet(10),0,10,10)
        assertEquals(AudioJitterBuffer.GAP,q.take(out,11,0))
        assertEquals(5,q.takeMissing())
        assertEquals(960,q.take(out,12,0));assertArrayEquals(packet(10),out)
        assertEquals(0,q.frames)
    }
    @Test fun onlyClosedIdrWithUnchangedCsdCanAvoidFlush(){
        val csd=byteArrayOf(0,0,0,1,0x67)
        assertTrue(NalContinuity.closedIdr("video/avc",ByteBuffer.wrap(byteArrayOf(0,0,0,1,0x65))))
        assertTrue(NalContinuity.closedIdr("video/hevc",ByteBuffer.wrap(byteArrayOf(0,0,0,1,38,1))))
        assertFalse(NalContinuity.closedIdr("video/hevc",ByteBuffer.wrap(byteArrayOf(0,0,0,1,42,1))))
        assertFalse(DecoderRecoveryPolicy.needsFlush(false,true,true,csd,csd.copyOf(),false))
        assertTrue(DecoderRecoveryPolicy.needsFlush(true,true,true,csd,csd,false))
        assertTrue(DecoderRecoveryPolicy.needsFlush(false,true,false,csd,csd,false))
        assertTrue(DecoderRecoveryPolicy.needsFlush(false,true,true,csd,byteArrayOf(1),false))
        assertTrue(DecoderRecoveryPolicy.needsFlush(false,true,true,csd,csd,true))
        assertEquals(4*1024*1024,DecoderRecoveryPolicy.inputHint(1920,1080,true))
        assertEquals(1920*1080,DecoderRecoveryPolicy.inputHint(1920,1080,false))
    }
    @Test fun substantialNetworkLossRequestsRepairWithoutProvenSocketOverflow(){
        val loss=VideoLinkFeedback(1,200,0,80,5,0,0,4,0,0)
        assertFalse(loss.receiverPressure())
        assertTrue(loss.repairPressure())
        assertFalse(loss.copy(expired=1).receiverPressure())
        assertFalse(loss.copy(lateFrames=5).repairPressure())
        assertTrue(loss.copy(lateFrames=2).repairPressure())
        assertTrue(loss.copy(lateFrames=5,repaired=8).repairPressure())
        assertFalse(loss.copy(socketDrops=2).repairPressure())
    }
    @Test fun networkPressureAndFilmPhaseStayIndependent(){
        val clean=VideoLinkFeedback(1,1000,15,0,0,0,0,1,0,0)
        assertTrue(clean.repairPressure());assertFalse(clean.receiverPressure())
        val congested=clean.copy(socketDrops=8)
        assertTrue(congested.receiverPressure());assertFalse(congested.repairPressure())
        assertFalse(clean.copy(repaired=0,decoderOverload=4).receiverPressure())
        assertTrue(clean.copy(fullBatches=4,pendingPeak=5,lateFrames=2).receiverPressure())
        assertEquals(123L,DecoderRecoveryPolicy.filmPhase(24f,60f,123L))
        assertEquals(0L,DecoderRecoveryPolicy.filmPhase(60f,60f,123L))
        assertEquals(0L,DecoderRecoveryPolicy.filmPhase(30f,30f,123L))
    }
}
