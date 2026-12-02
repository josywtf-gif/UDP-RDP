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
    private var lastRatePressure:Long?=null
    private var lastRateChange:Long?=null
    private var lastSlowSend:Long?=null
    private var cleanSince:Long?=null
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
    fun severe(now:Long)=samples.count { now-it.first in 0..500 && it.second>=100_000L }>=2
    // One control-owner rate policy. RX PHY rate is advisory, never a throughput estimate.
    // Isolated large IDRs or delayed probes must not cut image quality.
    fun targetBitrate(now:Long,current:Int,ceiling:Int,floor:Int,rxMbps:Int,
                      sendUs:Int,queueUs:Int,failed:Boolean,congested:Boolean):Int {
        if(floor>=ceiling)return ceiling
        val lowRx=rxMbps>0 && rxMbps.toLong()*1_000_000L<current.toLong()*3
        val freshRtt=lastPercentileAt!=Long.MIN_VALUE && now-lastPercentileAt in 0..750
        val highRtt=freshRtt && p95Us>=maxOf(30_000L,baselineUs.coerceAtMost(1_000_000L)*3) &&
            high.count { now-it in 0..500 }>=2
        val slow=sendUs>40_000
        val repeated=slow && lastSlowSend?.let { now-it in 0..500 }==true
        if(slow)lastSlowSend=now
        val overload=failed || congested || queueUs>=25_000 || repeated ||
            (slow && queueUs>=8_000) || (highRtt && (lowRx || sendUs>=20_000 || queueUs>=8_000)) || severe(now)
        if(overload) {
            lastRatePressure=now;cleanSince=null
            if(current>floor && (failed || lastRateChange?.let { now-it>=500 }!=false)) {
                lastRateChange=now
                return if(failed)floor else maxOf(floor,current-2_000_000)
            }
        } else if(!slow && queueUs<8_000 && !highRtt && !lowRx && freshRtt &&
            samples.lastOrNull()?.let { now-it.first in 0..500 }==true) {
            if(cleanSince==null)cleanSince=now
            if(current<ceiling && now-cleanSince!!>=8_000 &&
                lastRateChange?.let { now-it>=3_000 }!=false) {
                lastRateChange=now
                return minOf(ceiling,current+500_000)
            }
        } else cleanSince=null
        return current.coerceIn(floor,ceiling)
    }
    fun bitratePressure(now:Long)=lastRatePressure?.let { now-it in 0..1500 }==true
    fun loss(now:Long) { smoothUntil=maxOf(smoothUntil,now+3500) }
    fun smooth(now:Long)=now<smoothUntil
}
