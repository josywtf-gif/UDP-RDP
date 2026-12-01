package com.udprdp.common

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class CoreStabilityV73Test {
    @Test fun localPressureNeedsRepeatedEvidenceAndBlocksExtraFec() {
        val rate=EmergencyRateGovernor(12_000_000,4_000_000)
        val fec=FecPolicy()
        rate.observePressure(100,1)
        assertFalse(rate.congested(100))
        assertEquals(12_000_000,rate.update(100,false,0,true))
        rate.observePressure(350,1)
        assertTrue(rate.congested(350))
        assertEquals(8_000_000,rate.update(350,false,0,true))
        assertEquals(2,fec.update(350,true,rate.congested(350)))
        assertFalse(SyncRequestPolicy.allowed(600,350,400,true,false,true,pressure=true))
        assertTrue(SyncRequestPolicy.allowed(800,350,400,true,false,true,pressure=true))
        assertFalse(rate.congested(1850))
        assertEquals(3,fec.update(1850,false,false))
    }

    @Test fun transportAssemblyConsumesTheSharedDeltaBudget() {
        val b=PipelineBudget(60)
        val first=1_000_000_000L
        val assembled=first+100_000_000L
        assertEquals(first+b.deltaAgeNs,b.decodeDeadline(assembled,first))
        assertEquals(first+b.decodeQueueNs,b.decodeDeadline(first,first))
    }

    @Test fun poolBoundsLiveAndCachedStorage() {
        val p=VideoBufferPool(maxCachedBytes=8192,maxCached=2,maxLiveBytes=8192)
        val a=p.acquire(4096);val b=p.acquire(4096)
        assertEquals(8192,p.stats().inUseBytes)
        assertNull(p.tryAcquire(4096))
        a.close();a.close()
        val c=p.acquire(4096)
        assertSame(a.buffer,c.buffer)
        b.close();c.close()
        assertEquals(0,p.stats().inUseBytes)
        assertEquals(8192,p.stats().cachedBytes)
    }

    @Test fun splitParameterSetsSurviveIncrementalUpdates() {
        val csd=CodecConfigCache("video/avc")
        val sps=byteArrayOf(0,0,0,1,0x67,0x11)
        val pps=byteArrayOf(0,0,0,1,0x68,0x22)
        csd.offer(sps);csd.offer(pps)
        assertArrayEquals(sps+pps,csd.bytes())
        val sps2=byteArrayOf(0,0,0,1,0x67,0x33)
        csd.offer(sps2)
        assertArrayEquals(sps2+pps,csd.bytes())
        assertTrue(NalContinuity.usable("video/avc",ByteBuffer.wrap(byteArrayOf(0,0,0,1,0x65,1)),csd.bytes()))
    }

    @Test fun waitingForNetworkKeyDoesNotRestartHealthyDecoder() {
        assertFalse(RecoveryWatch.decoderStallEvidence(5000,4900,true,0,0))
        assertFalse(RecoveryWatch.decoderStallEvidence(5000,4900,true,2,4800))
        assertTrue(RecoveryWatch.decoderStallEvidence(5000,4900,true,3,4800))
        assertTrue(RecoveryWatch.decoderStallEvidence(5000,4900,false,0,0))
        assertFalse(RecoveryWatch.decoderStallEvidence(5000,2000,false,3,4800))
    }
    @Test fun codecRecordNormalizesToAnnexB() {
        val cache=CodecConfigCache("video/avc")
        cache.offer(byteArrayOf(1,0x64,0,0x1f,0xff.toByte(),0xe1.toByte(),0,2,0x67,0x11,1,0,2,0x68,0x22))
        assertArrayEquals(byteArrayOf(0,0,0,1,0x67,0x11,0,0,0,1,0x68,0x22),cache.bytes())
    }
    @Test fun partialCodecOutputNeverEscapesAsAFrame() {
        val au=PartialAccessUnit(8)
        val part=8
        assertSame(PartialAccessUnit.Result.Pending,au.accept(ByteBuffer.wrap(byteArrayOf(1,2)),100,part or 1,part))
        val out=au.accept(ByteBuffer.wrap(byteArrayOf(3,4)),100,0,part) as PartialAccessUnit.Result.Complete
        val data=ByteArray(out.data.remaining());out.data.get(data)
        assertArrayEquals(byteArrayOf(1,2,3,4),data);assertEquals(1,out.flags)
        assertSame(PartialAccessUnit.Result.Pending,au.accept(ByteBuffer.wrap(byteArrayOf(1)),200,part,part))
        assertSame(PartialAccessUnit.Result.Rejected,au.accept(ByteBuffer.wrap(byteArrayOf(2)),201,0,part))
        assertFalse(au.active)
    }
}
