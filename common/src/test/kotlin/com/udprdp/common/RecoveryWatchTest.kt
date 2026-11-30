package com.udprdp.common
import org.junit.Assert.*
import org.junit.Test
class RecoveryWatchTest {
    @Test fun staticScreenIsNotAFailure() {
        val w=RecoveryWatch();w.reset(100)
        repeat(100){i-> val now=100+i*250L;w.heartbeat(now,7,101,false);assertFalse(w.status(now,101).recovering) }
    }
    @Test fun controlLossAndRecovery() {
        val w=RecoveryWatch();w.reset(100)
        assertFalse(w.status(1599,0).recovering)
        assertTrue(w.status(1600,0).recovering)
        assertFalse(w.status(15099,0).expired)
        assertTrue(w.status(15100,0).expired)
        w.heartbeat(15101,1,0,false);assertFalse(w.status(15101,0).recovering)
    }
    @Test fun videoStallWithHealthyControl() {
        val w=RecoveryWatch();w.reset(100);w.heartbeat(100,0,0,false)
        repeat(8){i->w.heartbeat(350+i*250L,(i+1).toLong(),0,false)}
        assertTrue(w.status(2100,0).videoStalled)
        w.heartbeat(15000,8,0,false);assertFalse(w.status(15000,0).expired)
        w.heartbeat(15350,8,0,false);assertTrue(w.status(15350,0).expired)
        assertFalse(w.status(15351,15351).recovering)
    }
    @Test fun probeNeverTriggersVideoStall() {
        val w=RecoveryWatch();w.reset(100)
        repeat(100){i->val now=100+i*250L;w.heartbeat(now,i.toLong(),0,true);assertFalse(w.status(now,0).recovering)}
    }
}
