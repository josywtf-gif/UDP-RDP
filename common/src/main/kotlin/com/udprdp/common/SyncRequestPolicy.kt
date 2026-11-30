package com.udprdp.common

/** Coalesce late remote recovery requests, but allow a local reference reset
 * to obtain a new key picture sooner. Keep the existing outstanding timeout. */
object SyncRequestPolicy {
    fun allowed(now:Long,lastRequest:Long,lastKeyOutput:Long,needsKey:Boolean,outstanding:Boolean,nativeUdp:Boolean):Boolean {
        if(!nativeUdp)return now-lastRequest>=(if(outstanding)500L else 60L)
        if(!needsKey && lastKeyOutput!=Long.MIN_VALUE && now-lastKeyOutput<350L)return false
        val minimum=if(outstanding)500L else if(needsKey)160L else 350L
        return now-lastRequest>=minimum
    }
}
