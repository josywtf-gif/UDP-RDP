package com.udprdp.common

/** Observe continuous source backlog without dropping encoded references.
 * Used by the drain worker; the lifecycle worker rechecks before restarting. */
class SourceAgeMonitor {
    companion object {
        const val HIGH_AGE_US=250_000L
        const val SEVERE_AGE_US=400_000L
        const val HEALTHY_AGE_US=100_000L
        const val MAX_SAMPLE_GAP_MS=500L
    }
    private var sinceMs=0L
    private var severeSinceMs=0L
    private var healthySinceMs=0L
    private var lastSampleMs=0L

    @Synchronized fun observe(now:Long,ageUs:Long?) {
        val continuous=lastSampleMs>0L && now-lastSampleMs in 0L..MAX_SAMPLE_GAP_MS
        if(!continuous){sinceMs=0L;severeSinceMs=0L;healthySinceMs=0L}
        fun start(previous:Long)=if(previous>0L)previous else now.coerceAtLeast(1L)
        sinceMs=if(ageUs!=null && ageUs>=HIGH_AGE_US)start(sinceMs) else 0L
        severeSinceMs=if(ageUs!=null && ageUs>=SEVERE_AGE_US)start(severeSinceMs) else 0L
        healthySinceMs=if(ageUs!=null && ageUs in 0L until HEALTHY_AGE_US)start(healthySinceMs) else 0L
        lastSampleMs=now
    }

    private fun fresh(now:Long)=lastSampleMs>0L && now-lastSampleMs in 0L..MAX_SAMPLE_GAP_MS
    /** Silence is neither backlog nor evidence that a restart succeeded. */
    @Synchronized fun persistentSince(now:Long):Long = if(fresh(now))sinceMs else 0L
    @Synchronized fun severeSince(now:Long):Long = if(fresh(now))severeSinceMs else 0L
    @Synchronized fun healthySince(now:Long):Long = if(fresh(now))healthySinceMs else 0L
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
    companion object { const val COOLDOWN_MS=8000L; const val SUSTAINED_MS=2500L; const val SEVERE_SUSTAINED_MS=900L }
    fun shouldRestart(now:Long,highAgeSince:Long,ageUs:Long,lastRecoveryMs:Long?,attachedAt:Long,severeSince:Long=0L):Boolean {
        if(highAgeSince<=0 || attachedAt<=0 || now-attachedAt<1500L || ageUs<SourceAgeMonitor.HIGH_AGE_US)return false
        val severe=severeSince>0L && ageUs>=SourceAgeMonitor.SEVERE_AGE_US && now-severeSince>=SEVERE_SUSTAINED_MS
        return (severe || now-highAgeSince>=SUSTAINED_MS) &&
            lastRecoveryMs?.let{now-it>=COOLDOWN_MS}!=false
    }
}
