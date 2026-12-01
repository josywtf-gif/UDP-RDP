package com.udprdp.common

/** Send-worker only. Detect sustained serialization/queue pressure at actual
 * high cadence, not a single large IDR or a slow/unchanged video source. */
class FrameBudgetPressure(private val fps:Int) {
    private var lastPts=0L
    private var fastRun=0
    private val bad=ArrayDeque<Long>()
    private var lastSignal:Long?=null
    fun observe(now:Long,ptsUs:Long,sendUs:Long,queueUs:Long,key:Boolean):Boolean {
        if(fps<50)return false
        val step=ptsUs-lastPts
        lastPts=ptsUs
        if(step in 6_000..22_500)fastRun=minOf(8,fastRun+1)
        else if(step>30_000 || step<=0)fastRun=0
        while(bad.isNotEmpty() && now-bad.first()>500)bad.removeFirst()
        if(fastRun<4) { bad.clear();return false }
        if(key)return false
        val budget=1_000_000L/fps
        if(sendUs>=budget || (queueUs>=budget/3 && sendUs>=budget/2))bad.addLast(now)
        if(bad.size<3 || lastSignal?.let { now-it<500 }==true)return false
        bad.clear();lastSignal=now
        return true
    }
}
