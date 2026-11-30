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
