package com.udprdp.common

/** Source-clock pacing with a bounded delay, never accumulating vsync rounding error.
 * Learn actual capture cadence from PTS, not network arrival times. */
class FramePacer(fps:Int,refreshRate:Float) {
    private val intervals=LongArray(16)
    private var count=0
    private var cursor=0
    private var lastPts=-1L
    // Transit is measured on the receiver clock; the arbitrary source-clock
    // offset cancels when comparing samples. No cross-device sync is required.
    private val transit=LongArray(48)
    private var transitCount=0
    private var transitCursor=0
    private var phaseOffset=Long.MIN_VALUE
    private var budgetNs=8_000_000L
    var lastWaitNs=0L
        private set
    var lateFrames=0L
        private set
    private fun resetTimeline() {
        transitCount=0;transitCursor=0;phaseOffset=Long.MIN_VALUE
        budgetNs=8_000_000L;lastTarget=0;lastWaitNs=0
    }
    private var lastTarget=0L
    private var fastRun=0
    var estimatedFps=0f
        private set
    fun reset(){count=0;cursor=0;lastPts=-1;estimatedFps=0f;fastRun=0;resetTimeline()}
    fun target(now:Long,ptsUs:Long,vsyncNs:Long,balanced:Boolean,late:Boolean=false):Long {
        if(!balanced) { reset();return now }
        val step=if(lastPts>=0)ptsUs-lastPts else 0L
        if(step<=0 || step>250_000) {
            resetTimeline();fastRun=0
            if(step>250_000 || step<0) { count=0;cursor=0;estimatedFps=0f }
        } else if(step in 6_000..90_000) {
            // A film-to-game transition should not keep the film pacing budget.
            fastRun=if(step in 6_000..22_500)fastRun+1 else 0
            if(fastRun>=4 && estimatedFps in 1f..35f) {
                count=0;cursor=0;estimatedFps=0f;resetTimeline()
            }
            intervals[cursor]=step;cursor=(cursor+1)%intervals.size
            count=minOf(count+1,intervals.size)
            if(count>=12) {
                val sorted=intervals.copyOf(count).apply { sort() }
                val median=sorted[count/2]
                val stable=sorted.count { kotlin.math.abs(it-median)<=median/8 }>=count*3/4
                estimatedFps=if(stable) {
                    val measured=1_000_000f/median
                    val closest=listOf(24f,25f,30f,50f,60f,90f,120f).minByOrNull { kotlin.math.abs(it-measured) } ?: measured
                    if(kotlin.math.abs(closest-measured)<=closest*0.06f)closest else 0f
                } else 0f
            }
        }
        lastPts=ptsUs
        val sourceNs=ptsUs*1000L
        val arrivalOffset=now-sourceNs
        // Do not train the normal playout delay on a known stale picture.
        if(!late || transitCount==0) {
            transit[transitCursor]=arrivalOffset
            transitCursor=(transitCursor+1)%transit.size
            transitCount=minOf(transitCount+1,transit.size)
            val sorted=transit.copyOf(transitCount).apply { sort() }
            val baseline=sorted[0]
            val p90=sorted[(sorted.size-1)*9/10]
            val wantedBudget=(4_000_000L+p90-baseline).coerceIn(8_000_000L,17_000_000L)
            budgetNs=if(wantedBudget>budgetNs) minOf(wantedBudget,budgetNs+1_000_000L)
                else maxOf(wantedBudget,budgetNs-250_000L)
            val wantedOffset=baseline+budgetNs
            phaseOffset=if(phaseOffset==Long.MIN_VALUE)wantedOffset
                else phaseOffset+(wantedOffset-phaseOffset).coerceIn(-500_000L,1_000_000L)
        }
        // Large stalls must not shift the timeline on every delayed picture.
        // Surface/SurfaceFlinger handles the final display-vsync quantization.
        val due=if(late || phaseOffset==Long.MIN_VALUE)now else sourceNs+phaseOffset
        val target=maxOf(now,lastTarget,due).coerceAtMost(now+17_000_000L)
        if(late || due<now-2_000_000L)lateFrames++
        lastTarget=target;lastWaitNs=target-now
        return target
    }
}
