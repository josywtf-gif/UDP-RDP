package com.udprdp.common

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class LoopbackLtrTest {
    private fun hex(s:String)=s.chunked(2).map{it.toInt(16).toByte()}.toByteArray()
    private fun nal(s:String)=ByteBuffer.wrap(hex("00000001"+s))
    // Bounded header prefixes from the existing Qualcomm AVC LTR phone sample.
    private val config=hex("0000000167640033acb70126044f2cb3505060506d0a13700000000168ee06f2c0")
    private val idr="65b850f7fe5aa2de"
    private val p1="41e2b91045ffdbd3"
    private val p2="41e4208bffdbd3c0"
    private val p29="41fa258d1b7386ec"
    private val p30="41fc4a8fcf1a3771"
    private val p31="41feb913c68d71ad"
    @Test fun recognizesActualSampleHeadersAndRejectsUnknown() {
        val h=AvcLtrHeaders.from(config)!!
        assertTrue(h.picture(nal(idr))!!.marksZero)
        assertTrue(h.picture(nal(p1))!!.usesZero)
        assertFalse(h.picture(nal(p2))!!.usesZero)
        assertFalse(h.picture(nal(p29))!!.marksZero)
        assertTrue(h.picture(nal(p30))!!.marksZero)
        assertTrue(h.picture(nal(p31))!!.usesZero)
        assertNull(h.picture(nal("41")))
        assertNull(h.picture(nal(p1+"000001"+p1)))
        assertNull(AvcLtrHeaders.from(byteArrayOf(1,2)))
    }
    @Test fun needsDecodedAnchorAndExactRecoveryReference() {
        val g=LoopbackLtr{}
        g.key(config,nal(idr),10,1)
        assertFalse(g.begin(nal(p1),1,1))
        assertFalse(g.decoded(10,0))
        assertFalse(g.decoded(10,1))
        assertTrue(g.begin(nal(p1),1,10))
        assertTrue(g.takeUse(11))
        assertFalse(g.takeUse(12))
        assertFalse(g.candidate(nal(p2),12,1))
        assertTrue(g.expired(130))
        g.invalidate()
        assertFalse(g.waiting())
    }
    @Test fun recoveryCompletesOnlyAtMatchingOutput() {
        val g=LoopbackLtr{}
        g.key(config,nal(idr),100,1);g.decoded(100,1)
        // Skip frame 1 but use the actual sample's explicit slot-0 slice at frame
        // number 2 (edit only frame_num in the bounded header fixture).
        assertTrue(g.begin(nal(p1),1,10))
        assertTrue(g.takeUse(11))
        assertTrue(g.candidate(nal("41e4b91045ffdbd3"),102,1))
        assertFalse(g.decoded(102,2))
        assertFalse(g.decoded(101,1))
        assertTrue(g.decoded(102,1))
        assertFalse(g.waiting())
        assertFalse(g.begin(nal(p2),1,20))
        g.invalidate()
        assertFalse(g.decoded(102,1))
    }
    @Test fun remoteGapNeedsMatchingSenderAnchorAndExplicitReference() {
        val rx=LoopbackLtr{};val tx=LoopbackLtr{}
        rx.key(config,nal(idr),100,1);tx.key(config,nal(idr),100,8)
        assertFalse(rx.beginGap(nal(p2),1,10))
        rx.decoded(100,1)
        assertFalse(rx.beginGap(nal(p1),1,10))
        assertTrue(rx.beginGap(nal(p2),1,10))
        assertEquals(100L,rx.remoteAnchor())
        assertFalse(tx.allowRemoteUse(99,8))
        assertFalse(tx.allowRemoteUse(100,9))
        assertTrue(tx.allowRemoteUse(100,8))
        assertFalse(tx.allowRemoteUse(100,8))
        assertFalse(rx.authorizeRemote(99,11))
        assertTrue(rx.authorizeRemote(100,11))
        assertFalse(rx.candidate(nal(p2),102,1))
        assertTrue(rx.candidate(nal("41e6b91045ffdbd3"),103,1))
        assertTrue(rx.decoded(103,1))
    }
    @Test fun remoteGapWithoutAckOrExpiredAckCannotConfirm() {
        val rx=LoopbackLtr{}
        rx.key(config,nal(idr),100,1);rx.decoded(100,1)
        assertTrue(rx.beginGap(nal(p2),1,10))
        assertFalse(rx.candidate(nal("41e4b91045ffdbd3"),102,1))
        assertFalse(rx.authorizeRemote(100,130))
        assertTrue(rx.expired(130))
        rx.invalidate()
        assertFalse(rx.authorizeRemote(100,131))
    }
    @Test fun failedCommandFallsBackAndNewIdrInvalidatesPendingAttempt() {
        val g=LoopbackLtr{}
        g.key(config,nal(idr),10,0);g.decoded(10,0)
        assertTrue(g.begin(nal(p1),0,1));g.takeUse(2);g.commandFailed()
        assertTrue(g.expired(2));assertFalse(g.candidate(nal("41e4b91045ffdbd3"),12,0))
        g.key(config,nal(idr),20,0)
        assertFalse(g.waiting());assertFalse(g.begin(nal(p1),0,3))
    }
}
