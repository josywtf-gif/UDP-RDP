package com.udprdp.common

/** Only sustained sender/network pressure changes the video bitrate.
 * Decoder queue resets and corrected packets alone do not imply congestion.
 */
class GameRatePolicy(private val target:Int, codecMin:Int, private val enabled:Boolean, initial:Int=target) {
    private val floor=minOf(target,maxOf(codecMin,3_000_000,(target*60L/100).toInt()))
    private val severeFloor=minOf(target,maxOf(codecMin,2_000_000,target/4))
    private val recent=ArrayDeque<Long>()
    private var lastPressure:Long?=null
    private var lastChange:Long?=null
    private var lastEvent:Long?=null
    private var rate=if(enabled)initial.coerceIn(minOf(codecMin,target),target) else target
    private var firstUpdate=true
    private var lastLoss:Long?=null
    private var lastLossReduction:Long?=null
    fun update(now:Long,networkPressure:Boolean,localPressure:Boolean,severePressure:Boolean=false,confirmedLoss:Boolean=false,allowIncrease:Boolean=true):Int {
        if(!enabled)return target
        if(firstUpdate) { firstUpdate=false;if(rate<target) { lastPressure=now;lastChange=now } }
        while(recent.isNotEmpty() && now-recent.first()>2500)recent.removeFirst()
        val pressure=networkPressure || localPressure || severePressure
        if(pressure){
            lastPressure=now
            if(lastEvent?.let { now-it>=200 }!=false){recent.addLast(now);lastEvent=now}
        }
        val repeatedLoss=confirmedLoss && lastLoss?.let { now-it in 200..8000 }==true
        if(confirmedLoss){lastLoss=now;lastPressure=now}
        val since=lastChange?.let { now-it } ?: Long.MAX_VALUE
        // A previous spike is not a new congestion event. Only fresh evidence
        // can trigger another reduction, especially after a severe cut.
        if(severePressure && since>=1000 && rate>severeFloor) {
            rate=maxOf(severeFloor,(rate*75L/100).toInt());recent.clear();lastChange=now
        }else if(repeatedLoss && since>=1000 && lastLossReduction?.let { now-it>=4000 }!=false && rate>floor){
            rate=maxOf(floor,(rate*85L/100).toInt());recent.clear();lastChange=now;lastLossReduction=now
        }else if(pressure && recent.size>=3 && since>=1500 && rate>floor){
            rate=maxOf(floor,(rate*90L/100).toInt());recent.clear();lastChange=now
        }else if(allowIncrease && rate<target && lastPressure?.let { now-it>=4000 }==true && lastLoss?.let { now-it>=6000 }!=false && since>=2500){
            val step=if(rate<floor)target/20 else target/40
            rate=minOf(target,rate+maxOf(1,step));lastChange=now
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
