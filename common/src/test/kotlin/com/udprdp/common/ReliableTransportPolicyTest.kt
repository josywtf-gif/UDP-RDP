package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class ReliableTransportPolicyTest {
    @Test fun tcpHasIndependentBoundedBudget() {
        val budget=PipelineBudget(60)
        assertEquals(150000,budget.tcpSendBudgetUs(true,false,0))
        assertEquals(25000,budget.tcpSendBudgetUs(false,false,50_000_000))
        assertEquals(0,budget.tcpSendBudgetUs(false,false,75_000_000))
        assertEquals(120_000_000L,budget.tcpQueueAgeLimit(true,false))
        assertEquals(budget.sendQueueNs,budget.tcpQueueAgeLimit(false,false))
        assertEquals(45000,budget.nativeSendBudgetUs(false,false,0))
    }

    @Test fun reopenedUsbChannelSkipsOnlyRedundantReliableCooldown() {
        // Last request was for the broken connection. The existing transport
        // guard still prevents another request before 160ms or with a pending IDR.
        fun allowed(now:Long,fresh:Boolean,pending:Boolean=false,outstanding:Boolean=false,needsKey:Boolean=true):Boolean =
            SyncRequestPolicy.transportReady(now,1000,1000,pending,false,needsKey && !outstanding) &&
                SyncRequestPolicy.reliableAllowed(now,1000,1000,needsKey,outstanding,fresh)
        assertFalse(allowed(1159,true))
        assertTrue(allowed(1160,true))
        assertFalse(allowed(1160,false))
        assertFalse(allowed(1160,true,pending=true))
        assertFalse(allowed(1160,true,outstanding=true))
        assertFalse(allowed(1160,true,needsKey=false))
        // Once the one-shot exception is consumed, the old cooldown applies.
        assertFalse(allowed(1299,false))
        assertTrue(allowed(1300,false))
    }

    @Test fun reliableIdrRequestsAreCoalesced() {
        assertTrue(SyncRequestPolicy.reliableAllowed(1000,0,Long.MIN_VALUE,true,false))
        assertFalse(SyncRequestPolicy.reliableAllowed(1100,1000,1000,true,false))
        assertTrue(SyncRequestPolicy.reliableAllowed(1300,1000,1000,true,false))
        assertFalse(SyncRequestPolicy.reliableAllowed(1500,1000,1000,true,true))
        assertFalse(SyncRequestPolicy.reliableAllowed(1800,1000,1700,false,false))
        assertTrue(SyncRequestPolicy.reliableAllowed(2300,1000,1700,false,false))
    }
}
