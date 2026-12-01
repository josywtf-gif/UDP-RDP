package com.udprdp.common

/** Bound source backlog without breaking the encoded reference chain. */
class SourceAgeGuard(fps: Int) {
    private val limitUs = maxOf(120_000L, 6_000_000L / fps.coerceAtLeast(1))
    @Volatile var waitingFresh = false
        private set
    enum class Action { PASS, RESET, DROP, RESUME }
    fun observe(ageUs: Long?, key: Boolean = false): Action {
        if(ageUs == null) return if(waitingFresh) Action.DROP else Action.PASS
        if(ageUs > limitUs) {
            if(waitingFresh) return Action.DROP
            waitingFresh = true
            return Action.RESET
        }
        if(waitingFresh) {
            // Hysteresis: don't resume while the backlog is still substantial.
            if(ageUs > limitUs * 3 / 4 && !key) return Action.DROP
            waitingFresh = false
            return Action.RESUME
        }
        return Action.PASS
    }
}

/** Independent sender-side window, including discarded frames. */
class SourceAgeWindow {
    data class Snapshot(val count: Int, val p95Us: Long?, val p99Us: Long?, val maxUs: Long?, val stale: Int)
    private val ages = LongSampleWindow()
    private var stale = 0
    @Synchronized fun add(ageUs: Long?, dropped: Boolean) {
        if(ageUs != null && ages.size < 1024) ages.add(ageUs)
        if(dropped) stale++
    }
    @Synchronized fun snapshot(): Snapshot {
        ages.sort()
        val result=Snapshot(ages.size,ages.percentile(95),ages.percentile(99),ages.percentile(100),stale)
        ages.clear();stale=0
        return result
    }
}

/** Wall-clock recovery, even when codec output stops. */
class SourceRecoveryPolicy {
    companion object { const val COOLDOWN_MS=2000L }
    fun shouldRestart(now:Long,blockedSince:Long,ageUs:Long,lastRecoveryMs:Long?,attachedAt:Long):Boolean {
        if(blockedSince<=0 || attachedAt<=0 || now-attachedAt<500L)return false
        return now-blockedSince>=(if(ageUs>=250_000L)400L else 900L) &&
            lastRecoveryMs?.let{now-it>=COOLDOWN_MS}!=false
    }
}
