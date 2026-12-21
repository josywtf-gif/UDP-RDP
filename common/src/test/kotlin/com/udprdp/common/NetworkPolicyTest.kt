package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class NetworkPolicyTest {
    @Test fun feedbackFollowsDecoderAckAndRejectsReplays(){
        assertFalse(VideoLinkFeedback.accepts(4,101,5,4,100))
        assertFalse(VideoLinkFeedback.accepts(6,1,5,4,100))
        assertTrue(VideoLinkFeedback.accepts(5,1,5,4,100))
        assertFalse(VideoLinkFeedback.accepts(5,1,5,5,1))
        assertTrue(VideoLinkFeedback.accepts(5,2,5,5,1))
        assertTrue(VideoLinkFeedback.accepts(4,101,0,4,100))
        assertFalse(VideoLinkFeedback.accepts(4,100,0,4,100))
    }
    @Test fun linkUsesBurstEvidenceAndHold(){
        val l=AdaptiveLink()
        assertFalse(l.observe(0,8000))
        assertFalse(l.observe(100,100000))
        assertFalse(l.smooth(100))
        assertFalse(l.observe(150,90000))
        assertTrue(l.observe(200,85000))
        assertTrue(l.smooth(1000))
        assertFalse(l.smooth(3300))
        l.loss(3400);assertTrue(l.smooth(4000))
    }

    @Test fun cleanProbeAfterBurstIsNotAnotherCongestionVote() {
        val link=AdaptiveLink()
        repeat(12){link.observe(it*40L,8000)}
        link.observe(500,110000)
        link.observe(540,115000)
        assertTrue(link.observe(580,120000))
        assertTrue(link.severe(580))
        assertFalse(link.observe(900,8000))
        assertFalse(link.observe(1000,8000))
    }

    @Test fun fecAdapts(){
        val p=FecPolicy()
        assertEquals(3,p.update(0,false))
        assertEquals(2,p.update(10001,false))
        assertEquals(3,p.update(10002,true))
        assertEquals(2,p.update(20003,false))
    }

    @Test fun pacingNeverSchedulesOverOneFrame(){
        val p=FramePacer(60,60f)
        val now=1_000_000_000L
        repeat(50){i->
            val t=now+i*12_000_000L
            val due=p.target(t,1_000_000+i*16_667L,t-2_000_000L,true)
            assertTrue(due in t..(t+17_000_000L))
        }
        assertEquals(now,p.target(now,1000,now,false))
    }
}
