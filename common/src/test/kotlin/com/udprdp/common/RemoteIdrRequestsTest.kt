package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class RemoteIdrRequestsTest {
    @Test fun confirmationCancelsPendingAndLateRetries() {
        val r=RemoteIdrRequests()
        assertTrue(r.offer(1,2,1,false,true,true))
        assertEquals(true,r.take(1,2))
        assertNull(r.take(1,2))
        assertTrue(r.offer(1,2,1,false,true,false))
        assertTrue(r.offer(1,2,1,true,false,false))
        assertFalse(r.offer(1,2,1,false,true,true))
        assertNull(r.take(1,2))
    }
    @Test fun newLossSurvivesOlderConfirmationAndDecoderRestart() {
        val r=RemoteIdrRequests()
        r.offer(1,2,1,false,true,true)
        r.offer(1,2,2,false,true,true)
        assertFalse(r.offer(1,2,1,true,false,false))
        assertTrue(r.hasPending(1,2))
        r.offer(1,3,1,false,true,false)
        assertFalse(r.offer(1,2,2,true,false,false))
        assertFalse(r.hasPending(1,2))
        assertEquals(false,r.take(1,3))
        r.offer(2,1,1,false,true,true)
        assertFalse(r.offer(1,3,3,false,true,true))
        assertEquals(true,r.take(2,1))
    }
    @Test fun confirmationBeforeRequestAndFeedbackOnlyDoNotTriggerIdr() {
        val r=RemoteIdrRequests()
        r.offer(1,1,1,true,false,false)
        assertFalse(r.offer(1,1,1,false,true,true))
        assertNull(r.take(1,1))
        r.offer(1,1,2,false,false,true)
        assertNull(r.take(1,1))
        r.offer(1,1,2,false,true,true)
        r.offer(1,1,2,false,true,false)
        assertEquals(true,r.take(1,1))
    }
    @Test fun recoveryKeyPacingTracksRequestedEpisodeUntilMatchingConfirmation() {
        val r=RemoteIdrRequests()
        val budget=PipelineBudget(60)
        fun smooth(congested:Boolean=false,epoch:Long=2)=budget.adaptiveSendSmoothing(congested,true,
            r.hasUnconfirmedRequest(1,epoch),657237,10000000)
        assertTrue(smooth())
        r.offer(1,2,50,false,true,true)
        assertFalse(smooth())
        assertEquals(true,r.take(1,2))
        assertFalse(smooth())
        assertTrue(smooth(congested=true))
        assertTrue(smooth(epoch=3))
        r.offer(1,2,51,false,true,false)
        assertFalse(r.offer(1,2,50,true,false,false))
        assertFalse(smooth())
        assertEquals(false,r.take(1,2))
        assertTrue(r.offer(1,2,51,true,false,false))
        assertTrue(smooth())
        assertFalse(r.offer(1,2,51,false,true,true))
        assertTrue(smooth())
        r.offer(1,2,52,false,false,true)
        assertTrue(smooth())
        r.offer(1,2,52,false,true,true)
        assertFalse(smooth())
        assertTrue(PipelineBudget(30).adaptiveSendSmoothing(false,true,true,657237,10000000))
        assertTrue(budget.adaptiveSendSmoothing(false,true,true,32000,10000000))
        assertTrue(budget.adaptiveSendSmoothing(false,true,true,657237,25000000))
        r.offer(2,1,1,false,true,false)
        assertFalse(r.hasUnconfirmedRequest(1,2))
        assertTrue(r.hasUnconfirmedRequest(2,1))
    }

    @Test fun confirmedEpisodeDoesNotSuppressNewLossAfterKey() {
        val r=RemoteIdrRequests()
        // beta.267: episode 31 confirmed, new P AU failed 20ms later,
        // new loss episode 32 requested 101ms after the confirmation.
        assertTrue(r.offer(1,1,31,true,false,false))
        assertFalse(r.offer(1,1,31,false,true,true))
        assertNull(r.take(1,1))
        assertTrue(r.offer(1,1,32,false,true,true))
        assertFalse(r.offer(1,1,31,true,false,false))
        assertEquals(true,r.take(1,1))
        assertTrue(r.offer(1,1,32,true,false,false))
        assertFalse(r.offer(1,1,32,false,true,true))
        assertNull(r.take(1,1))
    }

    @Test fun nativeCooldownProtectsLocalResetsWithoutChangingUsbPolicy() {
        assertFalse(SyncRequestPolicy.nativeRecoveryReady(1349,1000,0,false,false,true))
        assertTrue(SyncRequestPolicy.nativeRecoveryReady(1350,1000,0,false,false,true))
        assertFalse(SyncRequestPolicy.nativeRecoveryReady(1500,1000,1300,false,false,true))
        assertTrue(SyncRequestPolicy.nativeRecoveryReady(1550,1000,1300,false,false,true))
        assertFalse(SyncRequestPolicy.nativeRecoveryReady(2000,1000,0,true,false,true))
        assertTrue(SyncRequestPolicy.transportReady(1160,1000,0,false,false,true))
    }
}
