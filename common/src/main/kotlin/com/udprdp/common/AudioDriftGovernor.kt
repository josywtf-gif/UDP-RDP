package com.udprdp.common

/** Sample every 20 ms of wall time, independent of packet sequence gaps.
 * Correct sustained drift slowly; do not chase individual arrival bursts. */
class AudioDriftGovernor(private val targetFrames:Int=780,private val maxFrames:Int=AudioQueuePolicy.MAX_FRAMES) {
    private var sum=0L
    private var count=0
    private var correction=0
    private var direction=0
    private var stableWindows=0
    fun resetWindow(){sum=0;count=0;direction=0;stableWindows=0}
    fun reset(){resetWindow();correction=0}
    fun sample(queuedFrames:Int):Int? {
        sum+=queuedFrames.coerceIn(0,maxFrames);count++
        if(count<50)return null
        val mean=(sum/count).toInt();sum=0;count=0
        val next=when{mean>targetFrames+300->1;mean<targetFrames-300->-1;else->0}
        if(next==direction)stableWindows++ else {direction=next;stableWindows=1}
        if(stableWindows>=2)correction=(correction+when {
            direction!=0 -> direction*48
            correction>0 -> -minOf(correction,24)
            correction<0 -> minOf(-correction,24)
            else -> 0
        }).coerceIn(-240,240)
        return 48_000+correction
    }
}
