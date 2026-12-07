package com.udprdp.common

/** Coalesce late remote recovery requests, but allow a local reference reset
 * to obtain a new key picture sooner. Keep the existing outstanding timeout. */
object SyncRequestPolicy {
    /** Native transport guard: one IDR in flight, then allow its arrival
     * and coalesce the requests already travelling in the opposite direction. */
    fun transportReady(now:Long,lastRequest:Long,lastSent:Long,pending:Boolean,pressure:Boolean,localReset:Boolean=false):Boolean {
        if(pending)return false
        if(localReset)return lastRequest<=0L || now-lastRequest>=(if(pressure)450L else 160L)
        if(lastRequest>0L && now-lastRequest<(if(pressure)750L else 450L))return false
        return lastSent<=0L || now-lastSent>=(if(pressure)450L else 250L)
    }
    /** A local invalidation must not bypass the UDP recovery cooldown repeatedly.
     * The TCP/legacy paths continue using their existing policy. */
    fun nativeRecoveryReady(now:Long,lastRequest:Long,lastSent:Long,pending:Boolean,pressure:Boolean,localReset:Boolean):Boolean {
        if(!transportReady(now,lastRequest,lastSent,pending,pressure,localReset))return false
        // A second local reset immediately after a requested IDR was sent is
        // a recovery cascade, not a new remote loss. Bound its retry rate.
        if(localReset && lastRequest>0L && lastSent>=lastRequest && lastSent-lastRequest<=250L &&
            now-lastRequest<(if(pressure)750L else 600L))return false
        // Only repeated remote recovery is slowed during pressure; keep the
        // existing local reset and first-key behaviour.
        val retry=if(pressure) { if(localReset)450L else 1000L } else 350L
        if(lastRequest>0L && now-lastRequest<retry)return false
        return lastSent<=0L || now-lastSent>=(if(pressure)450L else 250L)
    }
    /** Reliable transport has no packet-loss repair; coalesce decoder resets. */
    fun reliableAllowed(now:Long,lastRequest:Long,lastKeyOutput:Long,needsKey:Boolean,outstanding:Boolean,freshUsbChannel:Boolean=false):Boolean {
        // A newly opened USB video channel needs its own reference picture.
        // Caller still applies transportReady (including the pending-key guard
        // and minimum local-reset interval) and consumes this exception once.
        if(freshUsbChannel && needsKey && !outstanding)return true
        if(lastRequest>0L && now-lastRequest<(if(outstanding)750L else if(needsKey)300L else 750L))return false
        return needsKey || lastKeyOutput==Long.MIN_VALUE || now-lastKeyOutput>=500L
    }
    fun allowed(now:Long,lastRequest:Long,lastKeyOutput:Long,needsKey:Boolean,outstanding:Boolean,nativeUdp:Boolean,confirmedLoss:Boolean=false,pressure:Boolean=false):Boolean {
        if(!nativeUdp)return now-lastRequest>=(if(outstanding)500L else 60L)
        // A new IDR can be the largest burst in the entire stream. During proven
        // pressure, coalesce both local and remote requests while the transport recovers.
        if(pressure && lastRequest>0L) {
            if(!needsKey && lastKeyOutput!=Long.MIN_VALUE && now-lastKeyOutput<600L)return false
            return now-lastRequest >= if(outstanding)750L else if(needsKey)450L else 600L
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
