package com.udprdp.common

/** Drain-owner only. Measures timestamp age, not pure hardware encode latency.
 * Never drops references. Slow but fresh or quiet content is not a failure. */
class SourceHealthMonitor {
    companion object {
        const val STALE_AGE_US=150_000L
        const val RECOVERY_WINDOWS=2
        const val URGENT_AGE_US=250_000L
        // About five 60 Hz frame periods, sustained for four windows.
        const val ELEVATED_AGE_US=80_000L
        const val ELEVATED_RECOVERY_WINDOWS=4
    }
    data class Sample(val frames:Int,val valid:Int,val old:Int,val minAgeUs:Long,
        val maxAgeUs:Long,val outputSpanUs:Long,val ptsSpanUs:Long,
        val maxOutputGapUs:Long,val maxPtsGapUs:Long,val backwards:Int,
        val callbackMaxUs:Long,val severeWindows:Int,val elevated:Int,
        val elevatedWindows:Int,val maxExcessGapUs:Long) {
        fun needsRecovery():Boolean = severeWindows>=RECOVERY_WINDOWS || (severeWindows>=1 && minAgeUs>=URGENT_AGE_US) || elevatedWindows>=ELEVATED_RECOVERY_WINDOWS
        fun healthy():Boolean = valid>=12 && valid*10>=frames*9 && elevated==0 && maxAgeUs in 0 until ELEVATED_AGE_US && backwards==0
    }
    private var start=0L
    private var firstPts=0L
    private var lastPts=0L
    private var prevPts=0L
    private var prevOut=0L
    private var frames=0
    private var valid=0
    private var old=0
    private var elevated=0
    private var excessGap=0L
    private var elevatedStreak=0
    private var backwards=0
    private var minAge=Long.MAX_VALUE
    private var maxAge=0L
    private var outputGap=0L
    private var ptsGap=0L
    private var callbackMax=-1L
    private var streak=0
    private fun clearWindow() {
        start=0;firstPts=0;lastPts=0;frames=0;valid=0;old=0;elevated=0;excessGap=0;backwards=0
        minAge=Long.MAX_VALUE;maxAge=0;outputGap=0;ptsGap=0;callbackMax=-1
    }
    fun reset() { clearWindow();prevPts=0;prevOut=0;streak=0;elevatedStreak=0 }
    fun observe(nowUs:Long,ptsUs:Long,callbackUs:Long):Sample? {
        if(nowUs<=0)return null
        if(prevOut>0 && (nowUs<prevOut || nowUs-prevOut>1_500_000L))reset()
        if(start==0L)start=nowUs
        val interval=if(prevOut>0)nowUs-prevOut else 0L
        outputGap=maxOf(outputGap,interval)
        prevOut=nowUs;frames++
        if(callbackUs>=0)callbackMax=maxOf(callbackMax,callbackUs)
        if(ptsUs>0) {
            if(prevPts>0) {
                if(ptsUs<=prevPts)backwards++
                else {
                    val ptsInterval=ptsUs-prevPts
                    ptsGap=maxOf(ptsGap,ptsInterval)
                    if(interval>0)excessGap=maxOf(excessGap,interval-ptsInterval)
                }
            }
            prevPts=ptsUs
            if(firstPts==0L)firstPts=ptsUs
            lastPts=ptsUs
            val age=nowUs-ptsUs
            if(age in 0L..10_000_000L) {
                valid++;minAge=minOf(minAge,age);maxAge=maxOf(maxAge,age)
                if(age>=STALE_AGE_US)old++
                if(age>=ELEVATED_AGE_US)elevated++
            }
        }
        val span=nowUs-start
        if(span<1_000_000L)return null
        // 90% valid timestamps, 80% stale, at least 12 samples.
        val severe=span<=1_500_000L && valid>=12 && valid*10>=frames*9 &&
            old*5>=valid*4 && backwards==0 && callbackMax<=20_000L
        streak=if(severe)(streak+1).coerceAtMost(100) else 0
        // Only use the earlier recovery threshold with measured callback timing.
        // Fresh low-FPS scenes and isolated late frames must never trigger it.
        val sustained=span<=1_500_000L && valid>=12 && valid*10>=frames*9 &&
            elevated*5>=valid*4 && backwards==0 && callbackMax in 0L..10_000L
        elevatedStreak=if(sustained)(elevatedStreak+1).coerceAtMost(100) else 0
        val sample=Sample(frames,valid,old,if(valid>0)minAge else -1,
            if(valid>0)maxAge else -1,span,if(firstPts>0)lastPts-firstPts else -1,
            outputGap,ptsGap,backwards,callbackMax,streak,elevated,elevatedStreak,excessGap)
        clearWindow()
        return sample
    }
}
