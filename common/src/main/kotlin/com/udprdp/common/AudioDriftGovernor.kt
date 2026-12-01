package com.udprdp.common

/** Slow queue feedback, not network jitter tracking. A small playback-rate
 * correction compensates sustained producer/consumer clock mismatch.
 * Reset on flush/loss; do not chase individual packet arrival times. */
class AudioDriftGovernor {
    private var sum=0L
    private var count=0
    private var integral=0
    fun reset(){sum=0;count=0;integral=0}
    fun sample(queuedFrames:Int):Int? {
        sum+=queuedFrames.coerceIn(0,1440);count++
        if(count<200)return null
        val mean=(sum/count).toInt();sum=0;count=0
        integral=(integral+when{mean>840->48;mean<300->-48;else->-integral.signStep()}).coerceIn(-240,240)
        return 48_000+integral
    }
    private fun Int.signStep()=when{this>0->minOf(this,24);this<0->maxOf(this,-24);else->0}
}
