package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class SessionMetricsTest {
    @Test fun rangeIgnoresUnavailableAndDeduplicatesReplay() {
        val a = SessionMetrics.Accumulator()
        fun sample(x: Double?) = List<Double?>(SessionMetrics.labels.size) { if(it == 0) x else null }
        assertTrue(a.add(1, sample(57.0)))
        assertFalse(a.add(1, sample(0.0)))
        assertTrue(a.add(2, sample(null)))
        assertTrue(a.add(4, sample(49.0)))
        assertEquals(3L, a.samples)
        assertEquals(1L, a.missing)
        val r = a.ranges.first()
        assertEquals(2L, r.count)
        assertEquals(49.0, r.min, 0.0001)
        assertEquals(57.0, r.max, 0.0001)
        assertEquals(53.0, r.mean!!, 0.0001)
        assertNull(a.ranges[1].mean)
        assertFalse(a.add(5, listOf(1.0)))
    }
}
