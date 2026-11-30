package com.udprdp.common

import org.junit.Assert.*
import org.junit.Test

class StreamOverlayTest {
    @Test fun usesSurfaceFpsAndEndToEndEstimateWithoutChangingTelemetry(){
        val values=listOf<Double?>(60.0,59.0,23.98,15.75,8.44,12.01,48.37,16.91,0.0,0.0,0.0,0.0,7.0,11.97)
        assertEquals("1440 × 662 · 12,0 Мбит/с · 24 FPS · ≈ 48 мс",StreamOverlay.format(1440,662,values))
        assertEquals(14,values.size)
        assertEquals(11.97,values[13]!!,0.0)
        assertEquals(48.37,values[6]!!,0.0)
    }
    @Test fun missingOrIdleSamplesDoNotInventLatency(){
        assertEquals("662 × 1440 · — Мбит/с · — FPS · — мс",StreamOverlay.format(662,1440,emptyList()))
        assertEquals("662 × 1440 · — Мбит/с · 0 FPS · — мс",StreamOverlay.format(662,1440,listOf(0.0,0.0,0.0,null,null,null,44.0)))
        assertEquals("1440 × 662 · — Мбит/с · 24 FPS · — мс",StreamOverlay.format(1440,662,listOf(null,null,24.0,null,null,null,Double.NaN)))
    }
}
