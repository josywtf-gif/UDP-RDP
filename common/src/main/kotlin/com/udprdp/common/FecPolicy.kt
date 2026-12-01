package com.udprdp.common

/** Stronger parity during loss; clean links return to 20% redundancy. */
class FecPolicy {
    private var lastLoss:Long?=null
    private var first:Long?=null
    fun update(now:Long,loss:Boolean,congested:Boolean=false):Int {
        if(first==null)first=now
        if(loss)lastLoss=now
        // Preserve baseline repair but never increase traffic during proven saturation.
        if(congested)return 2
        // Fixed quality: parity is the only changing quantity. Keep the
        // conservative protection at startup and for ten seconds after loss.
        return if(now-(lastLoss ?: first ?: now)<10000)3 else 2
    }
}
