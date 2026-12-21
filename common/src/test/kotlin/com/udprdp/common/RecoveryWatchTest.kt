package com.udprdp.common
import org.junit.Assert.*
import org.junit.Test
class RecoveryWatchTest {
    @Test fun laterStallCannotExtendFirstPictureDeadline() {
        for(retry in listOf(false,true))for(blocked in listOf(false,true)){
            val w=RecoveryWatch();w.reset(100)
            w.heartbeat(100,0,0,false)
            repeat(8){ i->w.heartbeat(5000+i*250L,(i+1).toLong(),0,false,sourceBlocked=blocked) }
            assertTrue(w.status(6800,0).videoStalled)
            if(retry)w.retryPlayback(7000) else w.nextGeneration(7000)
            w.heartbeat(15099,9,0,false)
            assertFalse(w.status(15099,0).expired)
            assertTrue(w.status(15100,0).expired)
        }
    }
    @Test fun staleDemandBeforeRotationDoesNotExpireNewPicture() {
        val w=RecoveryWatch();w.reset(100)
        w.heartbeat(200,1,200,false)
        w.heartbeat(400,2,200,false)
        w.heartbeat(20000,2,200,false)
        w.nextGeneration(20100)
        assertFalse(w.status(20100,0).recovering)
        w.heartbeat(35099,3,0,false)
        assertFalse(w.status(35099,0).expired)
        assertTrue(w.status(35100,0).expired)
    }
    @Test fun isolatedUpdatesDoNotAccumulateStallTime() {
        val w=RecoveryWatch();w.reset(100)
        w.heartbeat(200,1,200,false)
        w.heartbeat(400,2,200,false)
        w.heartbeat(20000,3,200,false)
        assertFalse(w.status(20000,200).videoStalled)
    }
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
        w.heartbeat(15101,1,15101,false);assertFalse(w.status(15101,15101).recovering)
    }
    @Test fun videoStallWithHealthyControl() {
        val w=RecoveryWatch();w.reset(100);w.heartbeat(100,0,100,false)
        repeat(8){i->w.heartbeat(350+i*250L,(i+1).toLong(),0,false)}
        assertTrue(w.status(2100,0).videoStalled)
        w.heartbeat(14999,8,0,false);assertFalse(w.status(14999,0).expired)
        w.heartbeat(15350,8,0,false);assertTrue(w.status(15350,0).expired)
        assertFalse(w.status(15351,15351).recovering)
    }
    @Test fun initialPictureHasDeadlineEvenWithHealthyControl() {
        val w=RecoveryWatch();w.reset(100)
        w.heartbeat(15099,0,0,false)
        assertFalse(w.status(15099,0).expired)
        w.heartbeat(15100,0,0,false)
        assertTrue(w.status(15100,0).expired)
    }
    @Test fun generationRetryDoesNotExtendInitialDeadline() {
        val w=RecoveryWatch();w.reset(100)
        w.heartbeat(2200,0,0,false)
        assertTrue(w.status(2200,0).recovering)
        w.nextGeneration(2400)
        w.heartbeat(15099,0,0,false)
        assertFalse(w.status(15099,0).expired)
        assertTrue(w.status(15100,0).expired)
    }
    @Test fun decoderRetryKeepsOriginalStallDeadline() {
        val w=RecoveryWatch();w.reset(100);w.heartbeat(100,0,100,false)
        repeat(17){i->w.heartbeat(350+i*250L,(i+1).toLong(),100,false)}
        assertTrue(w.status(4350,100).videoStalled)
        w.retryPlayback(4350)
        w.heartbeat(15349,17,0,false)
        assertFalse(w.status(15349,0).expired)
        assertTrue(w.status(15350,0).expired)
    }
    @Test fun blockedSourceWithFrozenSequenceExpiresAcrossGenerations() {
        val w=RecoveryWatch();w.reset(100)
        w.heartbeat(100,7,100,false)
        w.heartbeat(200,7,100,false,sourceBlocked=true)
        w.heartbeat(1700,7,100,false,sourceBlocked=true)
        assertTrue(w.status(1700,100).videoStalled)
        w.nextGeneration(2000)
        w.heartbeat(15000,0,0,false,sourceBlocked=true)
        assertFalse(w.status(15000,0).expired)
        w.heartbeat(15200,0,0,false,sourceBlocked=true)
        assertTrue(w.status(15200,0).expired)
    }
    @Test fun generationChangePreservesPendingDemandDeadline() {
        val w=RecoveryWatch();w.reset(100);w.heartbeat(100,0,100,false)
        w.heartbeat(400,1,100,false);w.heartbeat(800,2,100,false)
        w.nextGeneration(900);w.heartbeat(15399,0,0,false)
        assertFalse(w.status(15399,0).expired)
        w.heartbeat(15400,0,0,false);assertTrue(w.status(15400,0).expired)
    }
    @Test fun asymmetricControlLoss() {
        val w=RecoveryWatch();w.reset(100)
        w.heartbeat(2100,1,200,false,2000)
        assertTrue(w.status(2100,200).recovering)
        w.heartbeat(2200,1,200,false,0)
        assertFalse(w.status(2200,200).recovering)
        w.heartbeat(18000,1,200,false,15000)
        assertTrue(w.status(18000,200).expired)
    }
    @Test fun freshWifiRecoveryInputDoesNotRestartDecoderForOldNetworkStall() {
        // beta.349: a new recovery IDR arrived just 30 ms before fallback.
        assertFalse(RecoveryWatch.decoderStallEvidence(5030,5020,false,0,0,5000))
        assertFalse(RecoveryWatch.decoderStallEvidence(5249,5240,false,0,0,5000))
        assertTrue(RecoveryWatch.decoderStallEvidence(5250,5240,false,0,0,5000))
        // The watchdog may sample now immediately before the input worker publishes.
        assertFalse(RecoveryWatch.decoderStallEvidence(5000,4990,false,0,0,5001))
        // Actual repeated input failures still qualify; network-only waits do not.
        assertTrue(RecoveryWatch.decoderStallEvidence(5030,5020,true,3,5025,5000))
        assertTrue(RecoveryWatch.decoderStallEvidence(5030,5020,false,3,5025,5000))
        assertFalse(RecoveryWatch.decoderStallEvidence(6000,5990,true,0,0,5000))
        assertFalse(RecoveryWatch.decoderStallEvidence(7000,5000,false,0,0,5000))
        // USB/other transports pass the default and preserve the original decision.
        assertTrue(RecoveryWatch.decoderStallEvidence(5030,5020,false,0,0))
    }
    @Test fun probeNeverTriggersVideoStall() {
        val w=RecoveryWatch();w.reset(100)
        repeat(100){i->val now=100+i*250L;w.heartbeat(now,i.toLong(),0,true);assertFalse(w.status(now,0).recovering)}
    }
}
