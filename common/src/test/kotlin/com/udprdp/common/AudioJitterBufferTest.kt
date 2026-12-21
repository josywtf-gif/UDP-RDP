package com.udprdp.common
import org.junit.Assert.*
import org.junit.Test

class AudioJitterBufferTest {
    private fun packet(id:Int)=ByteArray(960){id.toByte()}
    @Test fun trimUsesSequenceOrderAcrossWrapAndGap() {
        val q=AudioJitterBuffer();val out=ByteArray(960)
        q.offer(-1,packet(1),0,1,1)
        q.offer(1,packet(3),0,3,3)
        q.offer(0,packet(2),0,2,4)
        q.trim(480,5)
        assertEquals(240,q.takeDiscarded())
        assertEquals(960,q.take(out,6,0));assertEquals(2,out[0].toInt())
        q.offer(3,packet(5),0,5,7)
        q.trim(0,8)
        assertEquals(1,q.takeMissing());assertEquals(480,q.takeDiscarded())
        assertEquals(0,q.frames)
    }
    @Test fun reorderWaitsUntilPlayoutDeadline() {
        val q=AudioJitterBuffer();val out=ByteArray(960)
        q.offer(1,packet(1),0,1,1);assertEquals(960,q.take(out,2,960))
        assertEquals(AudioJitterBuffer.Offer.REORDERED,q.offer(3,packet(3),0,10_000_001,3))
        assertEquals(0,q.take(out,10_000_003,720))
        q.offer(2,packet(2),0,5_000_001,10_000_004)
        assertEquals(960,q.take(out,10_000_005,480));assertEquals(2,out[0].toInt())
        assertEquals(960,q.take(out,10_000_006,240));assertEquals(3,out[0].toInt())
        assertEquals(0,q.takeMissing())
    }
    @Test fun shortGapPreservesBothMissingPacketDurations() {
        val q=AudioJitterBuffer();val out=ByteArray(960)
        q.offer(1,packet(1),0,1,1);q.take(out,2,960)
        q.offer(4,packet(4),0,15_000_001,3)
        assertEquals(AudioJitterBuffer.GAP,q.take(out,4,0));assertEquals(1,q.takeMissing())
        assertEquals(AudioJitterBuffer.GAP,q.take(out,5,0));assertEquals(1,q.takeMissing())
        assertEquals(960,q.take(out,6,0));assertEquals(4,out[0].toInt())
        assertEquals(0,q.take(out,7,0))
    }
    @Test fun sixPacketsAcrossWrapDoNotAlias() {
        val q=AudioJitterBuffer();val out=ByteArray(960)
        val start=Int.MAX_VALUE-2
        repeat(6){i->q.offer(start+i,packet(i),0,1L+i,1L+i)}
        assertEquals(1440,q.frames)
        repeat(6){i->assertEquals(960,q.take(out,10L+i,0));assertEquals(i,out[0].toInt())}
        assertEquals(0,q.takeMissing())
    }
    @Test fun queueBudgetAndSequenceWrap() {
        val q=AudioJitterBuffer();val out=ByteArray(960)
        q.offer(Int.MAX_VALUE,packet(1),0,1,1)
        q.offer(Int.MIN_VALUE,packet(2),0,2,2)
        q.trim(240,3)
        assertEquals(240,q.takeDiscarded());assertEquals(240,q.frames)
        assertEquals(960,q.take(out,4,0));assertEquals(2,out[0].toInt())
        assertEquals(AudioJitterBuffer.Offer.LATE,q.offer(Int.MAX_VALUE,packet(1),0,1,5))
    }
}
