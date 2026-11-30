package com.udprdp.common

/** Only sustained sender/network pressure changes the video bitrate.
 * Decoder queue resets and corrected packets alone do not imply congestion.
 */
class GameRatePolicy(private val target:Int, codecMin:Int, private val enabled:Boolean) {
    private val floor=minOf(target,maxOf(codecMin,3_000_000,(target*60L/100).toInt()))
    private val recent=ArrayDeque<Long>()
    private var lastPressure:Long?=null
    private var lastChange:Long?=null
    private var lastEvent:Long?=null
    private var rate=target
    fun update(now:Long,networkPressure:Boolean,localPressure:Boolean):Int {
        if(!enabled)return target
        while(recent.isNotEmpty() && now-recent.first()>2500)recent.removeFirst()
        if(networkPressure || localPressure){
            lastPressure=now
            if(lastEvent?.let { now-it>=200 }!=false){recent.addLast(now);lastEvent=now}
        }
        val since=lastChange?.let { now-it } ?: Long.MAX_VALUE
        if(recent.size>=3 && since>=1500 && rate>floor){
            rate=maxOf(floor,(rate*90L/100).toInt());recent.clear();lastChange=now
        }else if(rate<target && lastPressure?.let { now-it>=2500 }==true && since>=1500){
            rate=minOf(target,rate+maxOf(1,target/20));lastChange=now
        }
        return rate
    }
}
/** Stronger parity during loss; clean links return to 20% redundancy. */
class FecPolicy {
    private var lastLoss:Long?=null
    private var first:Long?=null
    fun update(now:Long,loss:Boolean):Int {
        if(first==null)first=now
        if(loss)lastLoss=now
        return if(now-(lastLoss ?: first ?: now)<10000)3 else 2
    }
}
