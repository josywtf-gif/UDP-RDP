package com.udprdp.common

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class LtrRecoveryTest {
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
    @Test fun recoveryCompletesOnlyAtMatchingOutput() {
        val g=LtrRecovery{}
        g.key(config,nal(idr),100,1)
        assertFalse(g.beginGap(nal(p2),1,10))
        assertFalse(g.decoded(100,0))
        assertFalse(g.decoded(100,1))
        assertTrue(g.beginGap(nal(p2),1,10))
        assertTrue(g.authorizeRemote(100,11))
        assertFalse(g.candidate(nal(p2),102,1))
        assertTrue(g.candidate(nal("41e6b91045ffdbd3"),103,1))
        assertFalse(g.decoded(103,2))
        assertFalse(g.decoded(102,1))
        assertTrue(g.decoded(103,1))
        assertFalse(g.waiting())
        assertFalse(g.beginGap(nal("41eab91045ffdbd3"),1,20))
        g.invalidate()
        assertFalse(g.decoded(103,1))
    }
    @Test fun remoteGapNeedsMatchingSenderAnchorAndExplicitReference() {
        val rx=LtrRecovery{};val tx=LtrRecovery{}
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
        val rx=LtrRecovery{}
        rx.key(config,nal(idr),100,1);rx.decoded(100,1)
        assertTrue(rx.beginGap(nal(p2),1,10))
        assertFalse(rx.candidate(nal("41e4b91045ffdbd3"),102,1))
        assertFalse(rx.authorizeRemote(100,130))
        assertTrue(rx.expired(130))
        rx.invalidate()
        assertFalse(rx.authorizeRemote(100,131))
    }
    @Test fun manualOmissionRequiresConfirmedAnchorAndDoesNotAdvanceReference() {
        val g=LtrRecovery{}
        g.key(config,nal(idr),100,1)
        assertFalse(g.canTest())
        assertFalse(g.canTestDrop(nal(p1),1))
        g.decoded(100,1)
        assertTrue(g.canTest())
        assertFalse(g.canTestDrop(nal(idr),1))
        assertFalse(g.canTestDrop(nal(p1),2))
        assertFalse(g.canTestDrop(nal(p2),1))
        assertTrue(g.canTestDrop(nal(p1),1))
        assertTrue(g.canTestDrop(nal(p1),1))
        assertTrue(g.beginGap(nal(p2),1,10))
        assertFalse(g.canTest())
        assertFalse(g.canTestDrop(nal(p1),1))
    }
    @Test fun manualOmissionGateIsOneShotAndExpires() {
        val gate=LtrTestGate()
        assertTrue(gate.arm(10))
        assertFalse(gate.arm(11))
        assertTrue(gate.armed(12))
        assertTrue(gate.take(12))
        assertFalse(gate.take(13))
        assertFalse(gate.arm(13))
        gate.complete()
        assertTrue(gate.arm(20))
        assertFalse(gate.take(2020))
        assertTrue(gate.expire(2020))
        assertTrue(gate.arm(2021))
    }
    @Test fun timeoutAndNewIdrInvalidatePendingAttempt() {
        val g=LtrRecovery{}
        g.key(config,nal(idr),10,0);g.decoded(10,0)
        assertTrue(g.beginGap(nal(p2),0,1))
        assertTrue(g.expired(121))
        g.key(config,nal(idr),20,0)
        assertFalse(g.waiting())
        assertFalse(g.authorizeRemote(10,122))
        assertFalse(g.beginGap(nal(p2),0,123))
    }
}
