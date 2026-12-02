package com.udprdp.common

/** Coalesce late remote recovery requests, but allow a local reference reset
 * to obtain a new key picture sooner. Keep the existing outstanding timeout. */
object SyncRequestPolicy {
    fun allowed(now:Long,lastRequest:Long,lastKeyOutput:Long,needsKey:Boolean,outstanding:Boolean,nativeUdp:Boolean,confirmedLoss:Boolean=false,emergency:Boolean=false,pressure:Boolean=false):Boolean {
        if(!nativeUdp)return now-lastRequest>=(if(outstanding)500L else 60L)
        // A new IDR can be the largest burst in the entire stream. During proven
        // pressure, coalesce both local and remote requests until the rate can settle.
        if(pressure && lastRequest>0L) {
            if(!needsKey && lastKeyOutput!=Long.MIN_VALUE && now-lastKeyOutput<600L)return false
            return now-lastRequest >= if(outstanding)750L else if(needsKey)450L else 600L
        }
        if(emergency && !needsKey) {
            if(lastKeyOutput!=Long.MIN_VALUE && now-lastKeyOutput<600L)return false
            return now-lastRequest>=(if(outstanding)750L else 500L)
        }
        if(confirmedLoss && !outstanding) {
            if(!needsKey && lastKeyOutput!=Long.MIN_VALUE && now-lastKeyOutput<350L)return false
            return now-lastRequest>=if(needsKey)160L else 350L
        }
        if(!needsKey && lastKeyOutput!=Long.MIN_VALUE && now-lastKeyOutput<350L)return false
        val minimum=if(outstanding)350L else if(needsKey)160L else 350L
        return now-lastRequest>=minimum
    }
}
