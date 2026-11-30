package com.udprdp.common

import kotlin.math.roundToInt

/** Presentation only. The telemetry vector and saved diagnostic report stay intact. */
object StreamOverlay {
    private const val SURFACE_FPS=2
    private const val CAPTURE_TO_SURFACE_MS=6
    fun format(width:Int,height:Int,metrics:List<Double?>):String {
        val fps=metrics.getOrNull(SURFACE_FPS)?.takeIf { it.isFinite() && it>=0 }
        val age=metrics.getOrNull(CAPTURE_TO_SURFACE_MS)?.takeIf { it.isFinite() && it>=0 && fps!=null && fps>0 }
        return "${width} × ${height} · ${fps?.roundToInt() ?: "—"} FPS · ${age?.let { "≈ ${it.roundToInt()}" } ?: "—"} мс"
    }
}
