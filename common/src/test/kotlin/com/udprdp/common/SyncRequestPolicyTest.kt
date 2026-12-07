package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class SyncRequestPolicyTest {
    @Test fun transportGuardProtectsInFlightIdrAndCoalescesRetries(){
        assertFalse(SyncRequestPolicy.transportReady(2000,1000,0,true,false))
        assertFalse(SyncRequestPolicy.transportReady(1449,1000,0,false,false))
        assertTrue(SyncRequestPolicy.transportReady(1450,1000,0,false,false))
        assertFalse(SyncRequestPolicy.transportReady(1749,1000,1500,false,false))
        assertTrue(SyncRequestPolicy.transportReady(1750,1000,1500,false,false))
        assertFalse(SyncRequestPolicy.transportReady(1749,1000,0,false,true))
        assertTrue(SyncRequestPolicy.transportReady(1750,1000,0,false,true))
        assertTrue(SyncRequestPolicy.transportReady(1000,0,0,false,false))
    }
    @Test fun localFailureBypassesOnlyTheRemoteCooldown(){
        assertFalse(SyncRequestPolicy.transportReady(1160,1000,1100,true,false,true))
        assertFalse(SyncRequestPolicy.transportReady(1159,1000,1100,false,false,true))
        assertTrue(SyncRequestPolicy.transportReady(1160,1000,1100,false,false,true))
        assertFalse(SyncRequestPolicy.transportReady(1449,1000,1100,false,true,true))
        assertTrue(SyncRequestPolicy.transportReady(1450,1000,1100,false,true,true))
        assertFalse(SyncRequestPolicy.allowed(1449,1000,1100,true,false,true,pressure=true))
        assertTrue(SyncRequestPolicy.allowed(1450,1000,1100,true,false,true,pressure=true))
        assertFalse(SyncRequestPolicy.allowed(1450,1000,1100,true,true,true,pressure=true))
    }
    @Test fun localCascadeAfterSentIdrIsRateLimited(){
        assertTrue(SyncRequestPolicy.nativeRecoveryReady(1000,0,0,false,false,true))
        assertFalse(SyncRequestPolicy.nativeRecoveryReady(1599,1000,1100,false,false,true))
        assertTrue(SyncRequestPolicy.nativeRecoveryReady(1600,1000,1100,false,false,true))
        assertFalse(SyncRequestPolicy.nativeRecoveryReady(1749,1000,1100,false,true,true))
        assertTrue(SyncRequestPolicy.nativeRecoveryReady(1750,1000,1100,false,true,true))
        assertTrue(SyncRequestPolicy.nativeRecoveryReady(1350,1000,0,false,false,true))
        assertFalse(SyncRequestPolicy.nativeRecoveryReady(2000,1000,1100,true,false,true))
    }
    @Test fun pressureLimitsRemoteRetriesWithoutDelayingFirstOrLocalRecovery(){
        assertTrue(SyncRequestPolicy.nativeRecoveryReady(1000,0,0,false,true,false))
        assertFalse(SyncRequestPolicy.nativeRecoveryReady(1999,1000,1100,false,true,false))
        assertTrue(SyncRequestPolicy.nativeRecoveryReady(2000,1000,1100,false,true,false))
        assertTrue(SyncRequestPolicy.nativeRecoveryReady(1750,1000,1100,false,true,true))
        assertTrue(SyncRequestPolicy.nativeRecoveryReady(1450,1000,1100,false,false,false))
        assertFalse(SyncRequestPolicy.nativeRecoveryReady(3000,1000,1100,true,true,false))
        assertTrue(SyncRequestPolicy.transportReady(1750,1000,1100,false,true,false))
    }
    @Test fun suppressesRemoteIdrStorm(){
        assertFalse(SyncRequestPolicy.allowed(1100,900,1000,false,false,true))
        assertFalse(SyncRequestPolicy.allowed(1349,900,1000,false,false,true))
        assertTrue(SyncRequestPolicy.allowed(1350,900,1000,false,false,true))
    }
    @Test fun confirmedLossDoesNotRequestAnotherFreshIdr(){
        assertFalse(SyncRequestPolicy.allowed(1100,1000,1050,false,false,true,true))
        assertFalse(SyncRequestPolicy.allowed(1399,1000,1050,false,false,true,true))
        assertTrue(SyncRequestPolicy.allowed(1400,1000,1050,false,false,true,true))
        assertFalse(SyncRequestPolicy.allowed(1100,1000,1050,false,true,true,true))
        assertTrue(SyncRequestPolicy.allowed(1160,1000,1050,true,false,true,true))
    }
    @Test fun localResetCanRecoverEarlierButNotFlood(){
        assertFalse(SyncRequestPolicy.allowed(1159,1000,1100,true,false,true))
        assertTrue(SyncRequestPolicy.allowed(1160,1000,1100,true,false,true))
        assertFalse(SyncRequestPolicy.allowed(1349,1000,1100,true,true,true))
        assertTrue(SyncRequestPolicy.allowed(1350,1000,1100,true,true,true))
        assertTrue(SyncRequestPolicy.allowed(1060,1000,1000,false,false,false))
    }
}
