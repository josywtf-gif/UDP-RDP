package com.udprdp.common

/** For interactive cadence, the Surface compositor already aligns timed
 * buffers to the display. Avoid a second VSync reservation while absorbing
 * small source/decoder jitter inside a fraction of a frame. */
object PlaybackTimingPolicy {
    data class Timing(val phaseNs:Long,val budgetNs:Long)
    fun choose(targetFps:Int,sourceFps:Float,lowLatency:Boolean,vsyncNs:Long,budgetNs:Long):Timing {
        val fast=sourceFps>=50f || (sourceFps<=0f && targetFps>=50)
        val cap=if(fast) minOf(12_000_000L,1_000_000_000L/targetFps.coerceIn(1,240)) else 17_000_000L
        return Timing(if(!fast && lowLatency)vsyncNs else 0L,budgetNs.coerceIn(0L,cap))
    }
}
