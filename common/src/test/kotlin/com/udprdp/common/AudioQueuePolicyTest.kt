package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class AudioQueuePolicyTest {
    @Test fun limitsWritesToThirtyMsAndWholeSamples() {
        assertEquals(960,AudioQueuePolicy.allowedBytes(1200,1000))
        assertEquals(0,AudioQueuePolicy.allowedBytes(1440,960))
        assertEquals(4,AudioQueuePolicy.allowedBytes(0,7))
    }
    @Test fun playbackHeadWrapAndReset() {
        assertEquals(32,AudioQueuePolicy.queuedFrames(0x100000010L,-16))
        assertEquals(0,AudioQueuePolicy.queuedFrames(0,16))
        assertEquals(240,AudioQueuePolicy.queuedFrames(480,240))
    }
}
