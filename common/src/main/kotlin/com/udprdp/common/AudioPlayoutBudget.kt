package com.udprdp.common

/** Hardware headroom and the total PCM budget are deliberately separate.
 * A 20 ms AudioRecord burst must fit beside already scheduled real PCM.
 * Grow only on a real deadline miss and shrink after a quiet interval. */
class AudioPlayoutBudget {
    companion object {
        const val MAX_FRAMES=3360 // 70 ms software + hardware
        const val TRACK_FRAMES=2160 // 45 ms allocated hardware capacity
        const val MIN_TARGET=1200 // 25 ms
        const val MAX_TARGET=1920 // 40 ms
        const val DEADLINE_FRAMES=144 // 3 ms, not an entire capture burst
        fun needsConcealment(started:Boolean,headroom:Int):Boolean =
            started && headroom<=DEADLINE_FRAMES
    }
    var targetFrames=MIN_TARGET
        private set
    val totalFrames:Int get()=(targetFrames+1440).coerceAtMost(MAX_FRAMES)
    private var lastStarved:Long?=null
    private var lastChange:Long?=null
    fun update(nowMs:Long,starved:Boolean):Int {
        if(starved) {
            lastStarved=nowMs
            if(lastChange?.let{nowMs-it>=1000}!=false && targetFrames<MAX_TARGET) {
                targetFrames+=240;lastChange=nowMs
            }
        } else if(targetFrames>MIN_TARGET && lastStarved?.let{nowMs-it>=15000}==true &&
            lastChange?.let{nowMs-it>=5000}!=false) {
            targetFrames-=240;lastChange=nowMs
        }
        return targetFrames
    }
}
