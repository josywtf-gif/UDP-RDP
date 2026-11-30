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
    private var lastPressure:Long?=null
    fun observe(now:Long,rttUs:Long):Boolean {
        if(rttUs !in 1..2_000_000)return false
        if(rttUs<baselineUs)baselineUs=rttUs
        while(high.isNotEmpty() && now-high.first()>500)high.removeFirst()
        if(rttUs>=maxOf(30_000L,baselineUs*3)) {
            high.addLast(now)
            if(high.size>=3) {
                smoothUntil=maxOf(smoothUntil,now+2500)
                if(lastPressure?.let { now-it>=250 }!=false) {
                    lastPressure=now
                    return true
                }
            }
        }
        return false
    }
    fun loss(now:Long) { smoothUntil=maxOf(smoothUntil,now+2500) }
    fun smooth(now:Long)=now<smoothUntil
}
