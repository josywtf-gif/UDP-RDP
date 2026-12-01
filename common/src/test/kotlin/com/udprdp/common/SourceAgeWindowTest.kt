package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class SourceAgeWindowTest {
    @Test fun percentileWindowStillIncludesAllObservedFrames() {
        val w=SourceAgeWindow()
        repeat(100){w.add((it+1)*1000L,false)}
        val s=w.snapshot()
        assertEquals(100,s.count)
        assertEquals(95_000L,s.p95Us!!)
        assertEquals(99_000L,s.p99Us!!)
        assertEquals(100_000L,s.maxUs!!)
        assertEquals(0,s.stale)
        assertNull(w.snapshot().maxUs)
    }
}
