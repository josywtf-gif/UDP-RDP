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
    @Test fun nativeCooldownProtectsLocalResetsWithoutChangingUsbPolicy() {
        assertFalse(SyncRequestPolicy.nativeRecoveryReady(1349,1000,0,false,false,true))
        assertTrue(SyncRequestPolicy.nativeRecoveryReady(1350,1000,0,false,false,true))
        assertFalse(SyncRequestPolicy.nativeRecoveryReady(1500,1000,1300,false,false,true))
        assertTrue(SyncRequestPolicy.nativeRecoveryReady(1550,1000,1300,false,false,true))
        assertFalse(SyncRequestPolicy.nativeRecoveryReady(2000,1000,0,true,false,true))
        assertTrue(SyncRequestPolicy.transportReady(1160,1000,0,false,false,true))
    }
}
