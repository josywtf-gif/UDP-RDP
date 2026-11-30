package com.udprdp.common

/**
 * MediaCodec surface timestamps use the receiver monotonic clock.
 * Preserve sender cadence when possible but never schedule more than one frame ahead.
 * The display phase comes from Choreographer, not network arrivals.
 */
class FramePacer(fps:Int,refreshRate:Float) {
    private val frameNs=1_000_000_000L/fps.coerceAtLeast(1)
    private val displayNs=(1_000_000_000.0/refreshRate.coerceIn(24f,240f)).toLong()
    private var lastPts=-1L
    private var lastTarget=0L
    fun reset(){lastPts=-1L;lastTarget=0L}
    fun target(now:Long,ptsUs:Long,vsyncNs:Long,balanced:Boolean):Long {
        if(!balanced) { reset(); return now }
        val sourceStep=if(lastPts>=0 && ptsUs>lastPts)
            (ptsUs-lastPts).coerceAtMost(1_000_000L)*1000 else frameNs
        val cadence=if(lastTarget>0 && sourceStep in (frameNs/2)..(frameNs*2))
            lastTarget+sourceStep else now
        val due=maxOf(now,cadence.coerceAtMost(now+frameNs))
        val phase=if(vsyncNs>0 && now-vsyncNs in 0..500_000_000L) {
            val elapsed=(due-vsyncNs).coerceAtLeast(0)
            maxOf(now,vsyncNs+((elapsed+displayNs/2)/displayNs)*displayNs)
        } else due
        val target=if(phase>now+frameNs) due else phase
        lastPts=ptsUs;lastTarget=target
        return target
    }
}
