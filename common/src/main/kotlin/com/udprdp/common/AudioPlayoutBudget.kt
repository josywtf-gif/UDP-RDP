package com.udprdp.common

/** Grow only after actual starvation, not after a single delayed datagram.
 * Hardware target starts at 30 ms; software plus hardware never intentionally
 * exceeds 45 ms. Shrink slowly after a quiet interval. */
class AudioPlayoutBudget {
    companion object { const val MAX_FRAMES=2160; const val MIN_TARGET=1440; const val MAX_TARGET=1920 }
    var targetFrames=MIN_TARGET
        private set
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
