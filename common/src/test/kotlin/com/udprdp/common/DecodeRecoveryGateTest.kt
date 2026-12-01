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
    @Test fun explicitRecoverySupersedesOldNotice(){
        val g=DecodeRecoveryGate()
        assertTrue(g.fail(0))
        assertEquals(2,g.advance())
        assertFalse(g.consume())
        assertFalse(g.fail(1))
        assertTrue(g.fail(2))
    }
}
