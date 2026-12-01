package com.udprdp.common

/** Estimate a safe starting rate from PHY hints; these are not throughput measurements.
 * Unknown/ethernet endpoints do not impose a fictitious Wi-Fi link limit. */
object LinkBudget {
    fun initial(target:Int,codecMin:Int,txMbps:Int?,rxMbps:Int?,rttMs:Long?):Int {
        val link=listOfNotNull(txMbps,rxMbps).filter { it>0 }.minOrNull()
        val byLink=link?.let { (it.toLong()*200_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() } ?: target
        val fraction=if(rttMs!=null && rttMs>=50)50 else 70
        val start=minOf(byLink,(target.toLong()*fraction/100).toInt())
        return start.coerceIn(minOf(target,maxOf(codecMin,2_000_000)),target)
    }
}

/** Control-worker only. Isolated delayed probes are not congestion; use a time
 * window, a short hold and a cooldown so the pacer cannot oscillate per packet. */
class AdaptiveLink {
    private val high=ArrayDeque<Long>()
    private var baselineUs=Long.MAX_VALUE
    private var smoothUntil=0L
    private val samples=ArrayDeque<Pair<Long,Long>>()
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
        if(samples.size>=12) {
            val ordered=samples.map { it.second }.sorted()
            p95Us=ordered[(ordered.size*95+99)/100-1]
            p99Us=ordered[(ordered.size*99+99)/100-1]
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
    fun severe(now:Long)=samples.count { now-it.first in 0..500 && it.second>=100_000L }>=2
    fun loss(now:Long) { smoothUntil=maxOf(smoothUntil,now+3500) }
    fun smooth(now:Long)=now<smoothUntil
}
