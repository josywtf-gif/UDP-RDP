package com.udprdp.common
import org.junit.Assert.*
import org.junit.Test
class DecodeRecoveryGateTest {
    @Test fun inputFailureInvalidatesOnce(){
        val g=DecodeRecoveryGate()
        assertTrue(g.fail(0))
        assertEquals(1,g.get())
        assertFalse(g.fail(0))
        assertTrue(g.consume())
        assertEquals(1,g.get())
        assertFalse(g.consume())
        assertFalse(g.fail(0))
        assertTrue(g.fail(1))
        assertEquals(2,g.get())
    }
    @Test fun inputConfirmationExtendsOnlyToUsb60(){
        for(fps in listOf(30,60)) {
            assertTrue(DecodeRecoveryGate.requiresInputConfirmation(true,false,fps))
            assertFalse(DecodeRecoveryGate.requiresInputConfirmation(false,false,fps))
            assertEquals(fps==60,DecodeRecoveryGate.requiresInputConfirmation(false,true,fps))
        }
    }
    @Test fun queuedKeyRequiresMatchingInputAndOutputAndConfirmsOnlyOnce(){
        val g=DecodeRecoveryGate()
        g.queueRecoveryKey(10)
        g.queueRecoveryKey(11)
        assertFalse(g.confirmRecoveryKey(0,11))
        assertFalse(g.confirmRecoveryKey(0,10))
        assertFalse(g.markRecoveryKeySubmitted(0,11))
        assertTrue(g.markRecoveryKeySubmitted(0,10))
        assertFalse(g.markRecoveryKeySubmitted(0,10))
        assertFalse(g.confirmRecoveryKey(0,11))
        assertTrue(g.confirmRecoveryKey(0,10))
        assertFalse(g.confirmRecoveryKey(0,10))
        assertFalse(g.invalidateRecoveryKey())
    }
    @Test fun gapAndInputFailureCannotConfirmStaleRecoveryKey(){
        val g=DecodeRecoveryGate()
        g.queueRecoveryKey(10)
        assertTrue(g.markRecoveryKeySubmitted(0,10))
        assertTrue(g.invalidateRecoveryKey())
        g.queueRecoveryKey(11)
        assertFalse(g.confirmRecoveryKey(0,10))
        assertFalse(g.markRecoveryKeySubmitted(0,10))
        assertTrue(g.markRecoveryKeySubmitted(0,11))
        assertTrue(g.fail(0))
        assertFalse(g.confirmRecoveryKey(0,11))
        assertTrue(g.invalidateRecoveryKey())
        assertTrue(g.consume())
        g.queueRecoveryKey(12)
        assertFalse(g.confirmRecoveryKey(0,12))
        assertFalse(g.confirmRecoveryKey(1,11))
        assertFalse(g.confirmRecoveryKey(1,12))
        assertFalse(g.markRecoveryKeySubmitted(0,12))
        assertTrue(g.markRecoveryKeySubmitted(1,12))
        assertTrue(g.confirmRecoveryKey(1,12))
    }
    @Test fun explicitRecoverySupersedesOldNotice(){
        val g=DecodeRecoveryGate()
        assertTrue(g.fail(0))
        assertEquals(2,g.advance())
        assertFalse(g.consume())
        assertFalse(g.fail(1))
        assertTrue(g.fail(2))
    }
}
