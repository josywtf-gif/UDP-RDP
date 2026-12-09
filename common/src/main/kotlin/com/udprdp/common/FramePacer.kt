package com.udprdp.common

/** Source-clock pacing with a bounded delay, never accumulating vsync rounding error.
 * Learn actual capture cadence from PTS, not network arrival times. */
class FramePacer(fps:Int,refreshRate:Float,maxPacingNs:Long=17_000_000L) {
    companion object {
        const val SKIP_AUTO_FRAME=Long.MIN_VALUE
        const val AUTO_WAIT_MS=0
        const val DEFAULT_WAIT_MS=17
        const val USB_DEFAULT_WAIT_MS=15
        const val MAX_WAIT_MS=30

        // Zero or invalid values select the historical session-specific policy.
        fun normalizeWaitMs(value:Int):Int = if(value in 1..MAX_WAIT_MS)value else AUTO_WAIT_MS
        fun resolveWaitMs(requested:Int,fps:Int,gamingPace:Boolean,usb:Boolean=false):Int =
            normalizeWaitMs(requested).takeIf { it!=AUTO_WAIT_MS } ?: if(gamingPace && fps==60)14 else if(usb)USB_DEFAULT_WAIT_MS else DEFAULT_WAIT_MS
        // Existing presets and caps <=17 ms retain their one-period limit.
        // Explicit larger settings can use up to two source periods, still age-bounded.
        fun waitLimitNs(fps:Int,requestedNs:Long):Long {
            val period=1_000_000_000L/fps.coerceAtLeast(1)
            val requested=requestedNs.coerceIn(1L,MAX_WAIT_MS*1_000_000L)
            val periodLimit=if(requested>DEFAULT_WAIT_MS*1_000_000L)period*2+333_334L else
                (period+333_334L).coerceIn(5_000_000L,DEFAULT_WAIT_MS*1_000_000L)
            return minOf(requested,periodLimit)
        }
    }
    private val maxWaitNs=waitLimitNs(fps,maxPacingNs)
    private val minBudgetNs=minOf(8_000_000L,maxWaitNs)
    private var displayPeriodNs=0L
    private var lastAlignedTarget=0L
    var lastAligned=false
        private set
    var lastBypassed=false
        private set
    var lastDirect=false
        private set
    init { updateRefreshRate(refreshRate) }

    /** Refresh changes invalidate display phase, but not the source clock. */
    fun updateRefreshRate(hz:Float) {
        val period=if(hz.isFinite() && hz in 20f..240f) (1_000_000_000.0/hz).toLong() else 0L
        if(period==0L || displayPeriodNs==0L ||
            kotlin.math.abs(period-displayPeriodNs)>displayPeriodNs/100) {
            displayPeriodNs=period;lastAlignedTarget=0L
        }
    }

    /** Quantize against a recent display-phase timestamp. Keep the same
     * display phase for integer refresh/source ratios, never extend the wait
     * beyond the selected source-frame budget. Unavailable/stale phase uses PTS only. */
    private fun align(now:Long,due:Long,vsync:Long,stepUs:Long,waitNs:Long):Long? {
        val p=displayPeriodNs
        if(p<=0 || vsync<=0 || now-vsync !in -1_000_000L..(p*3))return null
        val earliest=maxOf(now+1_000_000L,lastTarget,
            if(lastAlignedTarget>0)lastAlignedTarget+p/2 else 0L)
        val deadline=now+waitNs
        if(earliest>deadline)return null
        val nearest=vsync+Math.floorDiv(due-vsync+p/2,p)*p
        val first=vsync+Math.floorDiv(earliest-vsync+p-1,p)*p
        var candidate=maxOf(first,nearest)
        if(estimatedFps>0f && lastAlignedTarget>0L) {
            val sourcePeriod=1_000_000_000.0/estimatedFps
            val ratio=sourcePeriod/p
            val slots=kotlin.math.round(ratio).toLong()
            val next=lastAlignedTarget+slots*p
            if(slots>=1 && kotlin.math.abs(ratio-slots)<0.035 &&
                kotlin.math.abs(stepUs*1000.0-sourcePeriod)<sourcePeriod*0.18 &&
                next in earliest..deadline && kotlin.math.abs(next-due)<=p/2+2_000_000L) {
                // Use the nearest current phase in case of tiny clock drift.
                candidate=vsync+Math.floorDiv(next-vsync+p/2,p)*p
            }
        }
        return candidate.takeIf { it in earliest..deadline }
    }
    private val intervals=LongArray(16)
    private val intervalScratch=LongArray(16)
    private val knownRates=floatArrayOf(24f,25f,30f,50f,60f,90f,120f)
    private var count=0
    private var cursor=0
    private var lastPts=-1L
    // Transit is measured on the receiver clock; the arbitrary source-clock
    // offset cancels when comparing samples. No cross-device sync is required.
    private val transit=LongArray(48)
    private val transitScratch=LongArray(48)
    private var transitCount=0
    private var transitCursor=0
    private var phaseOffset=Long.MIN_VALUE
    private var baseline=0L
    private var p90=0L
    private var budgetNs=minBudgetNs
    var lastWaitNs=0L
        private set
    var lateFrames=0L
        private set
    private fun resetTimeline() {
        transitCount=0;transitCursor=0;phaseOffset=Long.MIN_VALUE
        budgetNs=minBudgetNs;lastTarget=0;lastWaitNs=0;lastAlignedTarget=0;lastAligned=false;lastBypassed=false
    }
    private var lastTarget=0L
    private var fastRun=0
    var estimatedFps=0f
        private set
    private fun resetCadence(){count=0;cursor=0;lastPts=-1;estimatedFps=0f;fastRun=0;lastDirect=false;resetTimeline()}
    // Auto is opt-in. Observe all decoded source timestamps before selecting
    // presentation slots. Never reduce the encoder cap or skip encoded references.
    var autoFps=60
        private set
    var autoSourceFps=0
        private set
    private var autoLastPts=-1L
    private var autoWindowStart=-1L
    private var autoIntervals=0
    private var autoStableUs=0L
    private var autoOrigin=-1L
    private var autoSlot=-1L
    private fun resetAutoEvidence(ptsUs:Long=-1L) {
        autoLastPts=ptsUs;autoWindowStart=ptsUs;autoIntervals=0;autoStableUs=0
        autoSourceFps=0;autoOrigin=-1L;autoSlot=-1L
    }
    fun reset(){resetCadence();autoFps=60;resetAutoEvidence()}

    /** One-second source-clock windows with 2s down / 3s up hysteresis.
     * Return a bounded-pacer timestamp, or SKIP_AUTO_FRAME for a duplicate 30fps
     * slot. No waiting or buffering here. This observes capture cadence,
     * not the game's internal render counter. */
    fun autoPresentationPts(ptsUs:Long):Long {
        if(autoLastPts<0 || ptsUs-autoLastPts !in 1L..90_000L) {
            resetAutoEvidence(ptsUs)
        } else {
            autoLastPts=ptsUs
            autoIntervals++
            val span=ptsUs-autoWindowStart
            if(span>=1_000_000L) {
                val measured=autoIntervals*1_000_000.0/span
                autoSourceFps=kotlin.math.round(measured).toInt()
                val qualifies=if(autoFps==60)measured in 28.0..42.0 else measured in 55.0..70.0
                autoStableUs=if(qualifies)autoStableUs+span else 0L
                val threshold=if(autoFps==60)2_000_000L else 3_000_000L
                if(autoStableUs>=threshold) {
                    autoFps=if(autoFps==60)30 else 60
                    autoStableUs=0;autoOrigin=-1L;autoSlot=-1L
                    resetCadence()
                }
                autoWindowStart=ptsUs;autoIntervals=0
            }
        }
        if(autoFps==60)return ptsUs
        if(autoOrigin<0)autoOrigin=ptsUs
        // Round to the closest 30fps source-clock slot without accumulated
        // integer rounding error. No repeating pictures or deferred queue.
        val slot=((ptsUs-autoOrigin)*30+500_000L)/1_000_000L
        if(slot<=autoSlot)return SKIP_AUTO_FRAME
        autoSlot=slot
        return autoOrigin+slot*1_000_000L/30
    }
    fun target(now:Long,ptsUs:Long,vsyncNs:Long,balanced:Boolean,late:Boolean=false,remainingNs:Long=Long.MAX_VALUE):Long {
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
            if(count>=12 && (count==12 || cursor%4==0)) {
                System.arraycopy(intervals,0,intervalScratch,0,count)
                java.util.Arrays.sort(intervalScratch,0,count)
                val median=intervalScratch[count/2]
                var stableCount=0
                for(i in 0 until count)if(kotlin.math.abs(intervalScratch[i]-median)<=median/8)stableCount++
                estimatedFps=if(stableCount>=count*3/4) {
                    val measured=1_000_000f/median
                    var closest=knownRates[0]
                    for(i in 1 until knownRates.size)if(kotlin.math.abs(knownRates[i]-measured)<kotlin.math.abs(closest-measured))closest=knownRates[i]
                    if(kotlin.math.abs(closest-measured)<=closest*0.06f)closest else 0f
                } else 0f
            }
        }
        lastPts=ptsUs
        // Learn cadence even when the caller selects immediate output.
        // Only the existing caller-selected mode controls pacing.
        if(!balanced) {
            if(!lastDirect || transitCount!=0)resetTimeline()
            lastDirect=true;lastAligned=false;lastBypassed=late;lastWaitNs=0L;lastTarget=now
            if(late)lateFrames++
            return now
        }
        if(lastDirect)resetTimeline()
        lastDirect=false
        val sourceNs=ptsUs*1000L
        val arrivalOffset=now-sourceNs
        // Do not train the normal playout delay on a known stale picture.
        if(!late || transitCount==0) {
            transit[transitCursor]=arrivalOffset
            transitCursor=(transitCursor+1)%transit.size
            transitCount=minOf(transitCount+1,transit.size)
            if(transitCount<=4 || transitCursor%4==0) {
                System.arraycopy(transit,0,transitScratch,0,transitCount)
                java.util.Arrays.sort(transitScratch,0,transitCount)
                baseline=transitScratch[0]
                p90=transitScratch[(transitCount-1)*9/10]
            }
            val wantedBudget=(4_000_000L+p90-baseline).coerceIn(minBudgetNs,maxWaitNs)
            budgetNs=if(wantedBudget>budgetNs) minOf(wantedBudget,budgetNs+1_000_000L)
                else maxOf(wantedBudget,budgetNs-250_000L)
            val wantedOffset=baseline+budgetNs
            phaseOffset=if(phaseOffset==Long.MIN_VALUE)wantedOffset
                else phaseOffset+(wantedOffset-phaseOffset).coerceIn(-500_000L,1_000_000L)
        }
        // Never delay an already stale frame just to reach a display slot.
        // The PTS timeline remains continuous even when phase is unavailable.
        val due=if(late || phaseOffset==Long.MIN_VALUE)now else sourceNs+phaseOffset
        lastBypassed=late || due<now-2_000_000L
        val waitNs=minOf(maxWaitNs,remainingNs.coerceAtLeast(0))
        val aligned=if(late||waitNs==0L)null else align(now,due,vsyncNs,step,waitNs)
        val target=if(late)now else aligned ?: maxOf(now,lastTarget,due).coerceAtMost(now+waitNs)
        lastAligned=aligned!=null
        // A fallback does not erase the last real display slot until it is
        // past; otherwise the next frame may select the same future slot.
        if(aligned!=null)lastAlignedTarget=aligned
        else if(lastAlignedTarget<=now)lastAlignedTarget=0L
        if(lastBypassed)lateFrames++
        lastTarget=target;lastWaitNs=target-now
        return target
    }
}
