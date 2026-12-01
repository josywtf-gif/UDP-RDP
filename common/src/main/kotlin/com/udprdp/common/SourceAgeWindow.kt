package com.udprdp.common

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
