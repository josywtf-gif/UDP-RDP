package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class FecPressurePolicyTest {
    @Test fun isolatedRealExpiryUsesExistingProtectionOnlyForOptedInLtrPath(){
        // beta.310, 32s and 59s: ordinary repair count below 1%,
        // but one expired AU with real missing data shards.
        for(feedback in listOf(
            VideoLinkFeedback(32,1315,5,6,1,0,6,3,1,0),
            VideoLinkFeedback(59,1161,8,3,1,0,0,2,0,0),
            VideoLinkFeedback(104,1243,3,2,1,0,3,2,1,0))){
            assertFalse(feedback.repairPressure())
            assertTrue(feedback.repairPressure(true))
            assertFalse(feedback.copy(expired=0).repairPressure(true))
            assertFalse(feedback.copy(missingShards=0).repairPressure(true))
            assertFalse(feedback.copy(socketDrops=2).repairPressure(true))
            assertFalse(feedback.copy(fullBatches=4,pendingPeak=4,lateFrames=2).repairPressure(true))
        }
        val fec=FecPolicy()
        assertEquals(3,fec.update(0,false))
        assertEquals(2,fec.update(10000,false))
        assertEquals(3,fec.update(32000,true))
        assertEquals(2,fec.update(32001,false,true)) // actual congestion still wins
        assertEquals(3,fec.update(32002,false))
        assertEquals(3,fec.update(41999,false))
        assertEquals(2,fec.update(42000,false))
    }
    @Test fun fecPressureIsNormalizedWithinWindow(){
        assertFalse(FecPressurePolicy.alert(7,100))
        assertFalse(FecPressurePolicy.alert(8,1500))
        assertTrue(FecPressurePolicy.alert(12,1000))
        assertFalse(FecPressurePolicy.alert(100,0))
    }
}
