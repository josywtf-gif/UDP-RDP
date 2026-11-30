package com.udprdp.common

/**
 * User bitrate is fixed by default. Optional adaptation responds only to
 * repeated unrepaired network loss reports, not a local encoder/decoder reset.
 * All time values use one monotonic clock.
 */
class VideoRatePolicy(private val target:Int, codecMin:Int, private val enabled:Boolean) {
    private val floor=minOf(target,maxOf(codecMin,(target*70L/100).toInt()))
    private val recentLosses=ArrayDeque<Long>()
    private var lastLoss:Long?=null
    private var lastChange:Long?=null
    private var rate=target

    fun update(now:Long, networkLoss:Boolean):Int {
        if(!enabled) return target
        while(recentLosses.isNotEmpty() && now-recentLosses.first()>2000) recentLosses.removeFirst()
        if(networkLoss) {
            recentLosses.addLast(now)
            lastLoss=now
        }
        val sinceChange=lastChange?.let { now-it } ?: Long.MAX_VALUE
        if(recentLosses.size>=3 && sinceChange>=3000 && rate>floor) {
            rate=maxOf(floor,(rate*90L/100).toInt())
            recentLosses.clear()
            lastChange=now
        } else if(rate<target && lastLoss?.let { now-it>=4000 }==true && sinceChange>=2000) {
            rate=minOf(target,rate+maxOf(1,target/10))
            lastChange=now
        }
        return rate
    }
}
