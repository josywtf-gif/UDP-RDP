package com.udprdp.common

/** Control-worker only. Transport pressure may change pacing/FEC, never encoder bitrate. */
class LinkPressure {
    private var pressureAt:Long?=null
    private var pressureVotes=0
    private var pressureUntil=0L
    fun observePressure(now:Long,events:Int) {
        if(events<=0)return
        pressureVotes=if(pressureAt?.let{now-it<=1000}==true) minOf(8,pressureVotes+events.coerceAtMost(8)) else events.coerceAtMost(8)
        pressureAt=now
        if(pressureVotes>=2)pressureUntil=maxOf(pressureUntil,now+1500)
    }
    // Consecutive severe erasure reports are a recovery-load signal, not
    // proof of local socket saturation. Reuse the same bounded pressure hold.
    private var recoveryLossAt:Long?=null
    fun observeRecoveryLoss(now:Long,severe:Boolean) {
        if(severe && recoveryLossAt?.let { now-it in 0L..1500L }==true)observePressure(now,2)
        recoveryLossAt=if(severe)now else null
    }
    fun congested(now:Long)=now<pressureUntil
}
