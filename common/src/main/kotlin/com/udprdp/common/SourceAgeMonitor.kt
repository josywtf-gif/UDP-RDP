package com.udprdp.common

/** Observe continuous source backlog without dropping encoded references.
 * Used by the drain worker; the lifecycle worker rechecks before restarting. */
class SourceAgeMonitor {
    companion object { const val HIGH_AGE_US=250_000L; const val MAX_SAMPLE_GAP_MS=500L }
    @Volatile private var sinceMs=0L
    @Volatile private var lastSampleMs=0L

    fun observe(now:Long,ageUs:Long?) {
        if(ageUs==null || ageUs<HIGH_AGE_US) {
            sinceMs=0L;lastSampleMs=0L
            return
        }
        if(sinceMs==0L || now-lastSampleMs>MAX_SAMPLE_GAP_MS)sinceMs=now.coerceAtLeast(1L)
        lastSampleMs=now
    }

    /** Silence (e.g. static content) is not evidence of persistent old frames. */
    fun persistentSince(now:Long):Long =
        sinceMs.takeIf { it>0L && now-lastSampleMs in 0L..MAX_SAMPLE_GAP_MS } ?: 0L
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

/** A single bounded restart is justified only by sustained high source age. */
class SourceRecoveryPolicy {
    companion object { const val COOLDOWN_MS=8000L; const val SUSTAINED_MS=2500L }
    fun shouldRestart(now:Long,highAgeSince:Long,ageUs:Long,lastRecoveryMs:Long?,attachedAt:Long):Boolean {
        if(highAgeSince<=0 || attachedAt<=0 || now-attachedAt<1500L || ageUs<SourceAgeMonitor.HIGH_AGE_US)return false
        return now-highAgeSince>=SUSTAINED_MS &&
            lastRecoveryMs?.let{now-it>=COOLDOWN_MS}!=false
    }
}
