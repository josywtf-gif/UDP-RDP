package com.udprdp.common

/** Keep a source-clock phase across isolated decoder/network stalls. No
 * sleeps or extra queue; only early frames may use a bounded timed release. */
class InteractivePacer(fps:Int) {
    private val periodUs=1_000_000L/fps.coerceIn(1,240)
    private val maxWaitNs=minOf(8_000_000L,periodUs*1000/2)
    private var previousPts=-1L
    private var phase=Long.MIN_VALUE
    private var stable=0
    private var highRun=0
    private var lowRun=0
    private var irregularRun=0
    fun reset(){previousPts=-1;phase=Long.MIN_VALUE;stable=0;highRun=0;lowRun=0;irregularRun=0}
    fun target(now:Long,ptsUs:Long,remainingNs:Long,late:Boolean):Long {
        val step=if(previousPts>=0)ptsUs-previousPts else 0L
        previousPts=ptsUs
        val offset=now-ptsUs*1000
        if(phase==Long.MIN_VALUE || step<=0 || step>periodUs*4) {
            phase=offset;stable=0;highRun=0;lowRun=0;irregularRun=0;return now
        }
        if(step !in (periodUs*3/4)..(periodUs*5/4)) {
            if(++irregularRun>=3){phase=offset;stable=0;highRun=0;lowRun=0;irregularRun=0}
            return now
        }
        irregularRun=0
        if(late)return now
        stable=minOf(4,stable+1)
        val error=offset-phase
        highRun=if(error>8_000_000L)highRun+1 else 0
        lowRun=if(error< -2_000_000L)lowRun+1 else 0
        if(highRun>=6)phase+=minOf(error,1_000_000L)
        if(lowRun>=8)phase-=minOf(-error,500_000L)
        if(stable<4)return now
        val wait=(ptsUs*1000+phase-now).coerceIn(0L,minOf(maxWaitNs,remainingNs.coerceAtLeast(0)))
        return if(wait>1_000_000L)now+wait else now
    }
}
