package com.udprdp.common

/** Source-clock pacing with a bounded delay, never accumulating vsync rounding error.
 * Learn actual capture cadence from PTS, not network arrival times. */
class FramePacer(fps:Int,refreshRate:Float) {
    private val nominal=1_000_000L/fps.coerceAtLeast(1)
    private val displayNs=(1_000_000_000.0/refreshRate.coerceIn(24f,240f)).toLong()
    private val intervals=LongArray(16)
    private var count=0
    private var cursor=0
    private var lastPts=-1L
    private var anchorPts=-1L
    private var anchorNs=0L
    private var lastTarget=0L
    private var fastRun=0
    var estimatedFps=0f
        private set
    fun reset(){count=0;cursor=0;lastPts=-1;anchorPts=-1;anchorNs=0;lastTarget=0;estimatedFps=0f;fastRun=0}
    fun target(now:Long,ptsUs:Long,vsyncNs:Long,balanced:Boolean,late:Boolean=false):Long {
        if(!balanced) { reset();return now }
        val step=if(lastPts>=0)ptsUs-lastPts else 0L
        if(step<=0 || step>250_000) {
            anchorPts=-1;lastTarget=0;fastRun=0
            if(step>250_000 || step<0) { count=0;cursor=0;estimatedFps=0f }
        } else if(step in 6_000..90_000) {
            // A film-to-game transition should not keep the film pacing budget.
            fastRun=if(step in 6_000..22_500)fastRun+1 else 0
            if(fastRun>=4 && estimatedFps in 1f..35f) {
                count=0;cursor=0;estimatedFps=0f;anchorPts=-1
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
        val periodUs=if(estimatedFps>0)(1_000_000f/estimatedFps).toLong() else nominal
        val budget=if(periodUs>=30_000)12_000_000L else 6_000_000L
        // Already delayed pictures should not incur another phase wait. Keep
        // timestamps monotonic for any earlier picture scheduled on Surface.
        if(late) {
            val immediate=maxOf(now,lastTarget).coerceAtMost(now+budget)
            anchorPts=ptsUs;anchorNs=immediate;lastTarget=immediate
            return immediate
        }
        if(anchorPts<0) { anchorPts=ptsUs;anchorNs=now+budget/3 }
        var due=anchorNs+(ptsUs-anchorPts)*1000
        if(due<now-budget || due>now+budget) {
            anchorPts=ptsUs;anchorNs=now+budget/3;due=anchorNs
        }
        // Keep the source timeline separate from display phase; do not add one vsync every frame.
        val phase=if(periodUs>=30_000 && vsyncNs>0 && now-vsyncNs in 0..500_000_000L) {
            val next=vsyncNs+((due-vsyncNs+displayNs/2).coerceAtLeast(0)/displayNs)*displayNs
            next-2_000_000L
        } else due
        val target=maxOf(now,lastTarget,phase).coerceAtMost(now+budget)
        lastTarget=target
        return target
    }
}
