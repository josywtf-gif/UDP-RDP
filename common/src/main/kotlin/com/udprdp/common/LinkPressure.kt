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
    fun congested(now:Long)=now<pressureUntil
}
