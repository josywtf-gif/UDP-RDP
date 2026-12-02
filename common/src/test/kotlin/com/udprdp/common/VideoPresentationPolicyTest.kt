package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class VideoPresentationPolicyTest {
    @Test fun refreshMustMatchSourceCadence(){
        assertTrue(VideoPresentationPolicy.matchesRefresh(60,60f))
        assertTrue(VideoPresentationPolicy.matchesRefresh(60,59.94f))
        assertTrue(VideoPresentationPolicy.matchesRefresh(60,120f))
        assertFalse(VideoPresentationPolicy.matchesRefresh(60,50f))
        assertFalse(VideoPresentationPolicy.matchesRefresh(60,30f))
        assertFalse(VideoPresentationPolicy.matchesRefresh(60,90f))
        assertTrue(VideoPresentationPolicy.matchesRefresh(30,60f))
        assertFalse(VideoPresentationPolicy.matchesRefresh(0,60f))
        assertFalse(VideoPresentationPolicy.matchesRefresh(60,Float.NaN))
    }

    @Test fun remoteFuturePtsNeverReachesNativeDecoder() {
        assertEquals(1_000_000L,VideoPresentationPolicy.decoderPts(0L,254_000_000L,1_000_000_000L,true))
    }
    @Test fun arrivalPtsStayUniqueAcrossBurstsAndResync() {
        assertEquals(1_000_001L,VideoPresentationPolicy.decoderPts(1_000_000L,1L,999_000_000L,true))
    }
    @Test fun otherTransportsKeepExistingPtsContract() {
        assertEquals(1234L,VideoPresentationPolicy.decoderPts(0L,1234L,1_000_000_000L,false))
        assertEquals(1_000_000L,VideoPresentationPolicy.decoderPts(0L,0L,1_000_000_000L,false))
    }
    @Test fun sparseCallbacksAndStaticScreensDoNotCauseFallback() {
        assertFalse(VideoPresentationPolicy.callbackSilent(5000,0,4900,4900))
        assertFalse(VideoPresentationPolicy.callbackSilent(5000,4200,4900,4900))
        assertFalse(VideoPresentationPolicy.callbackSilent(5000,1000,1000,1000))
        assertFalse(VideoPresentationPolicy.callbackSilent(5000,1000,4900,4000))
        assertTrue(VideoPresentationPolicy.callbackSilent(5000,1000,4900,4900))
    }
}
