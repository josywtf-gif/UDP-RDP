package com.udprdp.common

/** Correct only early arrivals, never sleep the worker or accumulate a playout queue.
 * A late frame or discontinuity reanchors the timeline immediately. */
class InteractivePacer(fps:Int) {
    private val periodUs=1_000_000L/fps.coerceIn(1,240)
    private val maxWaitNs=minOf(5_000_000L,periodUs*1000/3)
    private var previousPts=-1L
    private var previousTarget=0L
    private var fastRun=0
    fun reset(){previousPts=-1;previousTarget=0;fastRun=0}
    fun target(now:Long,ptsUs:Long,remainingNs:Long,late:Boolean):Long {
        val step=if(previousPts>=0)ptsUs-previousPts else 0L
        previousPts=ptsUs
        if(late || step !in (periodUs*3/4)..(periodUs*5/4)) {
            fastRun=0;previousTarget=now;return now
        }
        fastRun=minOf(4,fastRun+1)
        val cap=minOf(maxWaitNs,remainingNs.coerceAtLeast(0))
        val desired=previousTarget+step*1000
        val wait=if(fastRun>=4 && cap>=1_000_000L) (desired-now).coerceIn(0L,cap) else 0L
        val target=if(wait>1_000_000L)now+wait else now
        previousTarget=target
        return target
    }
}
