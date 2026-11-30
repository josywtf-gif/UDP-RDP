package com.udprdp.common

/** Fast decrease under repeated pressure, slow recovery. User setting is a ceiling. */
class GameRatePolicy(private val target:Int, codecMin:Int, private val enabled:Boolean) {
    private val floor=minOf(target,maxOf(codecMin,2_000_000,(target*35L/100).toInt()))
    private val recent=ArrayDeque<Long>()
    private var lastPressure:Long?=null
    private var lastChange:Long?=null
    private var rate=target

    fun update(now:Long,networkPressure:Boolean,localPressure:Boolean):Int {
        if(!enabled) return target
        while(recent.isNotEmpty() && now-recent.first()>900) recent.removeFirst()
        if(networkPressure || localPressure) {
            recent.addLast(now)
            lastPressure=now
        }
        val sinceChange=lastChange?.let { now-it } ?: Long.MAX_VALUE
        if(recent.size>=2 && sinceChange>=600 && rate>floor) {
            rate=maxOf(floor,(rate*82L/100).toInt())
            recent.clear(); lastChange=now
        } else if(rate<target && lastPressure?.let { now-it>=3500 }==true && sinceChange>=1500) {
            rate=minOf(target,rate+maxOf(1,target/20))
            lastChange=now
        }
        return rate
    }
}
