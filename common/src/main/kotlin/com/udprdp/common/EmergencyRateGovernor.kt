package com.udprdp.common

/** Control-worker only. Never react to one late probe, and never change
 * resolution or FPS. Rate is temporary; the preset remains the ceiling. */
class EmergencyRateGovernor(private val ceiling:Int,private val floor:Int) {
    private var rate=ceiling
    private var lastChange:Long?=null
    private var lastBad:Long?=null
    private var goodSince:Long?=null
    private var lastLoss:Long?=null
    private var consecutiveLoss=0
    private var pressureAt:Long?=null
    private var pressureVotes=0
    private var pressureUntil=0L
    /** Sample aggregated sender/receiver evidence, never individual polling iterations. */
    fun observePressure(now:Long,events:Int) {
        if(events<=0)return
        pressureVotes=if(pressureAt?.let{now-it<=1000}==true) minOf(8,pressureVotes+events.coerceAtMost(8)) else events.coerceAtMost(8)
        pressureAt=now
        if(pressureVotes>=2)pressureUntil=maxOf(pressureUntil,now+1500)
    }
    fun congested(now:Long)=now<pressureUntil
    fun loss(now:Long) {
        consecutiveLoss=if(lastLoss?.let{now-it<=1000}==true) minOf(8,consecutiveLoss+1) else 1
        lastLoss=now
    }
    fun update(now:Long,severeRtt:Boolean,ackSilence:Long,healthy:Boolean):Int {
        val recentLoss=lastLoss?.let{now-it<=1000}==true && consecutiveLoss>=2
        val bad=congested(now) || ackSilence>=650 || (severeRtt && recentLoss) || (severeRtt && ackSilence>=350)
        if(bad) {
            lastBad=now;goodSince=null
            if(lastChange?.let{now-it>=800}!=false) {
                val next=maxOf(floor,rate*2/3).coerceAtMost(ceiling)
                if(next!=rate){rate=next;lastChange=now}
            }
        } else if(healthy && !severeRtt && !recentLoss && ackSilence<350) {
            if(goodSince==null)goodSince=now
            if(rate<ceiling && now-(goodSince ?: now)>=3000 && lastBad?.let{now-it>=3000}!=false &&
                lastChange?.let{now-it>=2000}!=false) {
                rate=minOf(ceiling,rate+maxOf(500000,ceiling/6));lastChange=now
            }
        } else goodSince=null
        return rate
    }
}
