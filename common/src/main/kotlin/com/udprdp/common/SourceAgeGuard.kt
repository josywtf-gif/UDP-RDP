package com.udprdp.common

/** Bound source backlog without breaking the encoded reference chain. */
class SourceAgeGuard(fps: Int) {
    private val limitUs = maxOf(120_000L, 6_000_000L / fps.coerceAtLeast(1))
    var waitingFresh = false
        private set
    enum class Action { PASS, RESET, DROP, RESUME }
    fun observe(ageUs: Long?): Action {
        if(ageUs == null) return if(waitingFresh) Action.DROP else Action.PASS
        if(ageUs > limitUs) {
            if(waitingFresh) return Action.DROP
            waitingFresh = true
            return Action.RESET
        }
        if(waitingFresh) {
            // Hysteresis: don't resume while the backlog is still substantial.
            if(ageUs > limitUs / 2) return Action.DROP
            waitingFresh = false
            return Action.RESUME
        }
        return Action.PASS
    }
}

/** Independent sender-side window, including discarded frames. */
class SourceAgeWindow {
    data class Snapshot(val count: Int, val p95Us: Long?, val p99Us: Long?, val maxUs: Long?, val stale: Int)
    private val ages = ArrayList<Long>(120)
    private var stale = 0
    @Synchronized fun add(ageUs: Long?, dropped: Boolean) {
        if(ageUs != null && ages.size < 1024) ages.add(ageUs)
        if(dropped) stale++
    }
    @Synchronized fun snapshot(): Snapshot {
        ages.sort()
        fun percentile(p: Int): Long? = if(ages.isEmpty()) null else ages[((ages.size*p+99)/100-1).coerceIn(0,ages.lastIndex)]
        val result=Snapshot(ages.size,percentile(95),percentile(99),ages.lastOrNull(),stale)
        ages.clear();stale=0
        return result
    }
}

/** Persistent source backlog, not network loss. An isolated slow frame must not recreate
 * the encoder. After a rebuild allow the capture pipeline to settle before another. */
class SourceRecoveryPolicy {
    private var since:Long?=null
    private var last:Long?=null
    private var count=0
    @Synchronized fun resetWindow() { since=null;last=null;count=0 }
    @Synchronized fun observe(now:Long,waitingFresh:Boolean,ageUs:Long?,lastRecoveryMs:Long?):Boolean {
        if(!waitingFresh || ageUs==null) { resetWindow();return false }
        if(last?.let { now-it>250 }!=false) { since=now;count=0 }
        last=now;count++
        val severe=ageUs>=250_000L
        val duration=now-(since ?: now)
        val cooldown=if(severe) 8_000L else 12_000L
        return count>=8 && duration>=(if(severe) 400L else 900L) &&
            lastRecoveryMs?.let { now-it>=cooldown }!=false
    }
}
