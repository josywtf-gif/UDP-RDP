package com.udprdp.common

/** Control-worker only. Isolated delayed probes are not congestion; use a time
 * window, a short hold and a cooldown so the pacer cannot oscillate per packet. */
class AdaptiveLink {
    private val high=ArrayDeque<Long>()
    private var baselineUs=Long.MAX_VALUE
    private var smoothUntil=0L
    private val samples=ArrayDeque<Pair<Long,Long>>()
    private val scratch=LongArray(64)
    private var lastPercentileAt=Long.MIN_VALUE
    var p95Us=0L
        private set
    var p99Us=0L
        private set
    private var lastPressure:Long?=null
    fun observe(now:Long,rttUs:Long):Boolean {
        if(rttUs !in 1..2_000_000)return false
        if(rttUs<baselineUs)baselineUs=rttUs
        samples.addLast(now to rttUs)
        while(samples.isNotEmpty() && (now-samples.first().first>2000 || samples.size>64))samples.removeFirst()
        if(samples.size>=12 && (lastPercentileAt==Long.MIN_VALUE || now-lastPercentileAt>=250)) {
            var n=0;for(sample in samples)scratch[n++]=sample.second
            java.util.Arrays.sort(scratch,0,n)
            p95Us=scratch[(n*95+99)/100-1]
            p99Us=scratch[(n*99+99)/100-1]
            lastPercentileAt=now
        }
        while(high.isNotEmpty() && now-high.first()>500)high.removeFirst()
        // An old high percentile must not turn subsequent clean probes into
        // congestion events. Require three genuinely delayed fresh probes.
        if(rttUs>=maxOf(30_000L,baselineUs*3)) {
            high.addLast(now)
            if(high.size>=3) {
                smoothUntil=maxOf(smoothUntil,now+3000)
                if(lastPressure?.let { now-it>=250 }!=false) {
                    lastPressure=now
                    return true
                }
            }
        }
        return false
    }
    fun percentileAgeMs(now:Long):Long = if(lastPercentileAt==Long.MIN_VALUE)-1 else (now-lastPercentileAt).coerceAtLeast(0)
    fun severe(now:Long)=samples.count { now-it.first in 0..500 && it.second>=100_000L }>=2
    fun loss(now:Long) { smoothUntil=maxOf(smoothUntil,now+3500) }
    fun smooth(now:Long)=now<smoothUntil
}
