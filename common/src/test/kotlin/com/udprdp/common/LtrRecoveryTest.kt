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
    @Test fun senderKeyBindsOnlyToFinalQueueEpoch() {
        val tx=LtrRecovery(renewable=true){}
        tx.key(config,nal(idr),100,-1)
        assertFalse(tx.allowRemoteUse(100,2))
        tx.commitQueuedKey(3)
        tx.commitQueuedKey(4)
        assertFalse(tx.allowRemoteUse(100,2))
        assertFalse(tx.allowRemoteUse(100,4))
        assertTrue(tx.allowRemoteUse(100,3))
    }
    @Test fun allSixProfilesUseExistingLtrWithCapablePeers() {
        for(edge in listOf(720,1080,1440))for(fps in listOf(30,60)) {
            assertTrue(LtrRecovery.peerProfile(true,edge*16/9,edge,fps))
            assertTrue(LtrRecovery.peerProfile(true,edge,edge*16/9,fps))
            assertEquals(edge==1080 && fps==60,LtrRecovery.peerProfile(false,edge*16/9,edge,fps))
            for(transport in listOf("native","native_smooth","tcp"))
                assertTrue(LtrRecovery.eligible(true,"video/avc",true,transport))
        }
        assertFalse(LtrRecovery.peerProfile(true,1920,1080,120))
        assertFalse(LtrRecovery.eligible(false,"video/avc",true,"native"))
        assertFalse(LtrRecovery.eligible(true,"video/hevc",true,"native"))
        assertFalse(LtrRecovery.eligible(true,"video/avc",false,"native"))
        assertFalse(LtrRecovery.eligible(true,"video/avc",true,"legacy"))
    }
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
    @Test fun largeAnnexBScanPreservesExactNalBoundaries() {
        val h=AvcLtrHeaders.from(config)!!
        val expected=h.picture(nal(p2))!!
        val head=hex("00000001"+p2)
        // Header-parser fixture, not a decodable compressed picture.
        for(shift in 0..3){
            val au=ByteArray(786045+shift){0x55.toByte()}
            head.copyInto(au)
            hex("00000301").copyInto(au,head.size+shift)
            fun direct(bytes:ByteArray):ByteBuffer =
                ByteBuffer.allocateDirect(bytes.size+3).apply {position(3);put(bytes);flip();position(3)}
            assertEquals(expected,h.picture(ByteBuffer.wrap(au)))
            assertEquals(expected,h.picture(direct(au)))
            for(prefix in listOf("000001","00000001")){
                assertEquals(expected,h.picture(direct(au+hex(prefix+"0680"))))
                assertNull(h.picture(direct(au+hex(prefix+p2)))) // second slice still rejected
                assertNull(h.picture(direct(au+hex(prefix)))) // empty NAL still rejected
            }
        }
        val payload=hex(p2)+ByteArray(200){0x55.toByte()}
        val lengthPrefixed=ByteBuffer.allocate(4+payload.size).putInt(payload.size).put(payload)
        lengthPrefixed.flip()
        assertEquals(expected,h.picture(lengthPrefixed))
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
    @Test fun isolatedLocalSendFailureReusesRemoteProofWithoutConsumingUse() {
        val tx=LtrRecovery(renewable=true){}
        val rx=LtrRecovery(renewable=true){}
        tx.key(config,nal(idr),100,8);rx.key(config,nal(idr),100,1)
        assertFalse(tx.reserveLocalGap(100,8)) // never sacrifice anchor
        assertFalse(tx.reserveLocalGap(101,9)) // stale epoch
        assertTrue(tx.healthy(nal(p1),101,8))
        assertTrue(tx.healthy(nal(p2),102,8))
        assertTrue(tx.reserveLocalGap(101,8))
        assertFalse(tx.reserveLocalGap(102,8)) // another local failure -> IDR
        assertFalse(rx.beginGap(nal(p2),1,10)) // no decoded anchor yet
        rx.decoded(100,1)
        assertTrue(rx.beginGap(nal(p2),1,10))
        assertFalse(tx.allowRemoteUse(99,8))
        assertTrue(tx.allowRemoteUse(100,8)) // actual receiver request
        assertFalse(tx.reserveLocalGap(103,8))
        tx.remoteUseIssued(11,8)
        assertTrue(rx.authorizeRemote(100,11))
        assertFalse(rx.candidate(nal(p2),102,1))
        val repair="41e6b91045ffdbd3"
        assertTrue(tx.healthy(nal(repair),103,8))
        assertTrue(rx.candidate(nal(repair),103,1))
        assertTrue(rx.decoded(103,1))
        assertTrue(tx.takeRenewal(511,8))
        assertTrue(tx.healthy(nal("41e84a8fcf1a3771"),104,8))
        assertFalse(tx.reserveLocalGap(104,8))
        assertTrue(tx.reserveLocalGap(105,8)) // parsed new anchor
        tx.invalidate()
        assertFalse(tx.reserveLocalGap(106,8))
        val periodic=LtrRecovery{}
        periodic.key(config,nal(idr),100,8)
        assertFalse(periodic.reserveLocalGap(101,8))
    }
    @Test fun ackFromControlWorkerDoesNotNeedUiDispatchAndRetainsDeadline() {
        val rx=LtrRecovery{}
        rx.key(config,nal(idr),100,1);rx.decoded(100,1)
        assertTrue(rx.beginGap(nal(p2),1,10))
        val worker=java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            // No UI event loop: authorize directly on the control worker.
            assertTrue(worker.submit<Boolean>{rx.authorizeRemote(100,11)}.get(2,java.util.concurrent.TimeUnit.SECONDS))
            assertFalse(rx.candidate(nal(p2),102,1))
            assertTrue(rx.candidate(nal("41e6b91045ffdbd3"),103,1))
            assertTrue(rx.decoded(103,1))
            rx.key(config,nal(idr),200,1);rx.decoded(200,1)
            assertTrue(rx.beginGap(nal(p2),1,200))
            assertFalse(worker.submit<Boolean>{rx.authorizeRemote(200,320)}.get(2,java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(rx.expired(320))
        } finally {worker.shutdownNow()}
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
    @Test fun realNativeLossWaitsForOneCompleteSuccessorWithinBudget() {
        val g=LtrRecovery{}
        g.key(config,nal(idr),100,1)
        assertEquals(LtrRecovery.GapAction.IDR,LtrRecovery.nativeGap(1,false,g.canRecover(),100,-1))
        g.decoded(100,1)
        assertEquals(LtrRecovery.GapAction.TRY,LtrRecovery.nativeGap(1,true,g.canRecover(),100,-1))
        assertEquals(LtrRecovery.GapAction.WAIT,LtrRecovery.nativeGap(1,false,g.canRecover(),100,-1))
        assertEquals(LtrRecovery.GapAction.WAIT,LtrRecovery.nativeGap(0,false,g.canRecover(),110,100))
        assertEquals(LtrRecovery.GapAction.TRY,LtrRecovery.nativeGap(0,true,g.canRecover(),124,100))
        assertTrue(g.beginGap(nal(p2),1,124,100))
        assertTrue(g.authorizeRemote(100,125))
        assertFalse(g.expired(219))
        assertTrue(g.expired(220)) // total deadline from native loss, not successor
    }
    @Test fun realNativeLossNeverDefersMultipleOrUnprovenHoles() {
        val gap=LtrRecovery.Companion
        assertEquals(LtrRecovery.GapAction.IDR,gap.nativeGap(2,false,true,100,-1))
        assertEquals(LtrRecovery.GapAction.IDR,gap.nativeGap(1,true,true,110,100))
        assertEquals(LtrRecovery.GapAction.IDR,gap.nativeGap(0,false,true,125,100))
        assertEquals(LtrRecovery.GapAction.IDR,gap.nativeGap(0,true,true,125,100))
        assertEquals(LtrRecovery.GapAction.IDR,gap.nativeGap(0,true,false,110,100))
        val g=LtrRecovery{}
        g.key(config,nal(idr),100,1);g.decoded(100,1)
        assertFalse(g.beginGap(nal(p1),1,110,100))
        assertFalse(g.beginGap(nal(p2),2,110,100))
        assertFalse(g.beginGap(nal(p2),1,220,100))
        assertTrue(g.canRecover())
    }
    @Test fun renewablePolicyIncludesAdbTcpWithoutChangingOtherTransports() {
        assertTrue(LtrRecovery.supportsRenewal("native",false))
        assertTrue(LtrRecovery.supportsRenewal("native_smooth",false))
        assertTrue(LtrRecovery.supportsRenewal("tcp",true))
        assertFalse(LtrRecovery.supportsRenewal("tcp",false))
        assertFalse(LtrRecovery.supportsRenewal("legacy",false))
        assertFalse(LtrRecovery.supportsRenewal("native",true))
    }
    @Test fun renewedAnchorAllowsSecondRecoveryOnlyAfterDecodedMark() {
        val rx=LtrRecovery(renewable=true){}
        val tx=LtrRecovery(renewable=true){}
        val use3="41e6b91045ffdbd3"
        val mark4="41e84a8fcf1a3771"
        val next6="41ec208bffdbd3c0"
        val use7="41eeb91045ffdbd3"
        rx.key(config,nal(idr),100,1);tx.key(config,nal(idr),100,8)
        rx.decoded(100,1)
        assertTrue(tx.healthy(nal(p1),101,8))
        assertTrue(tx.healthy(nal(p2),102,8))
        assertTrue(rx.beginGap(nal(p2),1,10))
        assertTrue(tx.allowRemoteUse(100,8))
        tx.remoteUseIssued(11,8)
        assertFalse(tx.takeRenewal(1000,8)) // command alone
        assertTrue(rx.authorizeRemote(100,11))
        assertFalse(rx.candidate(nal(p2),102,1))
        assertTrue(tx.healthy(nal(use3),103,8))
        assertTrue(rx.candidate(nal(use3),103,1))
        assertTrue(rx.decoded(103,1))
        assertFalse(rx.canRecover())
        assertFalse(tx.takeRenewal(510,8))
        assertFalse(tx.takeRenewal(511,9))
        assertTrue(tx.takeRenewal(511,8))
        assertFalse(tx.takeRenewal(512,8))
        assertFalse(tx.allowRemoteUse(100,8)) // MARK command is not proof
        assertTrue(tx.healthy(nal(mark4),104,8))
        assertTrue(rx.healthy(nal(mark4),104,1))
        assertFalse(rx.canRecover())
        assertFalse(rx.decoded(104,9))
        assertFalse(rx.canRecover())
        assertFalse(tx.allowRemoteUse(100,8)) // overwritten identity
        assertFalse(rx.decoded(104,1)) // confirms anchor, not recovery
        assertTrue(rx.canRecover())
        assertTrue(tx.healthy(nal("41eab91045ffdbd3"),105,8))
        assertTrue(tx.healthy(nal(next6),106,8))
        assertTrue(rx.beginGap(nal(next6),1,1000))
        assertEquals(104L,rx.remoteAnchor())
        assertTrue(tx.allowRemoteUse(104,8))
        assertFalse(rx.authorizeRemote(100,1001))
        assertTrue(rx.authorizeRemote(104,1001))
        assertFalse(rx.candidate(nal(next6),106,1))
        assertTrue(rx.candidate(nal(use7),107,1))
        assertTrue(rx.decoded(107,1))
        assertFalse(rx.canRecover())
    }
    @Test fun markBeforeRecoveryOutputCannotRearmAndLegacyPolicyStaysStrict() {
        for(renewable in listOf(false,true)){
            val rx=LtrRecovery(renewable=renewable){}
            rx.key(config,nal(idr),100,1);rx.decoded(100,1)
            assertTrue(rx.beginGap(nal(p2),1,10))
            assertTrue(rx.authorizeRemote(100,11))
            assertFalse(rx.candidate(nal(p2),102,1))
            assertTrue(rx.candidate(nal("41e6b91045ffdbd3"),103,1))
            if(!renewable)assertTrue(rx.decoded(103,1))
            assertFalse(rx.healthy(nal("41e84a8fcf1a3771"),104,1))
            assertFalse(rx.canRecover())
            assertFalse(rx.decoded(104,1))
        }
    }
    @Test fun renewalCannotSurviveEpochOrRearmWithoutBitstreamMark() {
        val tx=LtrRecovery(renewable=true){}
        tx.key(config,nal(idr),100,8)
        assertTrue(tx.allowRemoteUse(100,8))
        tx.remoteUseIssued(1,8)
        assertTrue(tx.healthy(nal(p1),101,8))
        assertTrue(tx.takeRenewal(501,8))
        assertFalse(tx.allowRemoteUse(100,8))
        assertFalse(tx.allowRemoteUse(101,8))
        tx.invalidate()
        assertFalse(tx.takeRenewal(1000,8))
        assertFalse(tx.allowRemoteUse(100,8))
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
