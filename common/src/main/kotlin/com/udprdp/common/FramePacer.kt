package com.udprdp.common

/** Optional one-frame pacing. Distinct slots at the display cadence; no future backlog. */
class FramePacer(fps:Int,refreshRate:Float) {
    private val frameNs=1_000_000_000L/fps.coerceAtLeast(1)
    private val displayNs=(1_000_000_000.0/refreshRate.coerceIn(24f,240f)).toLong()
    private var lastTarget=0L
    private var lastPts=-1L
    fun reset(){lastTarget=0;lastPts=-1}
    fun target(now:Long,ptsUs:Long,vsyncNs:Long,balanced:Boolean):Long {
        if(!balanced) { reset();return now }
        val period=maxOf(frameNs,displayNs)
        val step=if(lastPts>=0 && ptsUs>lastPts)
            ((ptsUs-lastPts).coerceAtMost(1_000_000L)*1000).coerceIn(period/2,period*2)
            else period
        val desired=if(lastTarget>0 && now-lastTarget<period*2) maxOf(now,lastTarget+step) else now
        val due=desired.coerceAtMost(now+frameNs)
        // Release just before the upcoming display tick rather than at its deadline.
        val phase=if(vsyncNs>0 && now-vsyncNs in 0..500_000_000L) {
            val next=vsyncNs+((due-vsyncNs+displayNs-1).coerceAtLeast(0)/displayNs)*displayNs
            (next-2_000_000L).coerceAtLeast(now)
        } else due
        val target=phase.coerceAtMost(now+frameNs)
        lastPts=ptsUs;lastTarget=target;return target
    }
}
