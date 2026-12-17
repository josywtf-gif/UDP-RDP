package com.udprdp.common

/** Coalesce late remote recovery requests, but allow a local reference reset
 * to obtain a new key picture sooner. Keep the existing outstanding timeout. */
object SyncRequestPolicy {
    /** Native transport guard: one IDR in flight, then allow its arrival
     * and coalesce the requests already travelling in the opposite direction. */
    fun transportReady(now:Long,lastRequest:Long,lastSent:Long,pending:Boolean,pressure:Boolean,localReset:Boolean=false,timing:FixedFpsPolicy.Idr=FixedFpsPolicy.FPS60.idr):Boolean {
        if(pending)return false
        if(localReset)return lastRequest<=0L || now-lastRequest>=(if(pressure)timing.pressureLocalMs else timing.localMs)
        if(lastRequest>0L && now-lastRequest<(if(pressure)timing.pressureRemoteMs else timing.remoteMs))return false
        return lastSent<=0L || now-lastSent>=(if(pressure)timing.pressureLocalMs else timing.sentMs)
    }
    /** A local invalidation must not bypass the UDP recovery cooldown repeatedly.
     * The TCP/legacy paths continue using their existing policy. */
    fun nativeRecoveryReady(now:Long,lastRequest:Long,lastSent:Long,pending:Boolean,pressure:Boolean,localReset:Boolean,timing:FixedFpsPolicy.Idr=FixedFpsPolicy.FPS60.idr):Boolean {
        if(!transportReady(now,lastRequest,lastSent,pending,pressure,localReset,timing))return false
        // A second local reset immediately after a requested IDR was sent is
        // a recovery cascade, not a new remote loss. Bound its retry rate.
        if(localReset && lastRequest>0L && lastSent>=lastRequest && lastSent-lastRequest<=timing.sentMs &&
            now-lastRequest<(if(pressure)timing.pressureCascadeMs else timing.cascadeMs))return false
        // Only repeated remote recovery is slowed during pressure; keep the
        // existing local reset and first-key behaviour.
        val retry=if(pressure) { if(localReset)timing.pressureLocalMs else timing.pressureRetryMs } else timing.retryMs
        if(lastRequest>0L && now-lastRequest<retry)return false
        return lastSent<=0L || now-lastSent>=(if(pressure)timing.pressureLocalMs else timing.sentMs)
    }
    /** During recurring Wi-Fi gaps a second request can arrive while the first
     * is still gated. Use only the interval between the two existing guards.
     * The remote queue must verify the repeat timestamp when consuming it. */
    fun remoteRepeatFloor(now:Long,lastRequest:Long,lastSent:Long,needsKey:Boolean,outstanding:Boolean,
                          timing:FixedFpsPolicy.Idr):Long =
        if(!needsKey && !outstanding && lastRequest>0L && lastSent>=lastRequest &&
            now-lastRequest in timing.pressureRemoteMs until timing.pressureRetryMs)
            lastRequest+timing.pressureRemoteMs else 0L

    /** Reliable transport has no packet-loss repair; coalesce decoder resets. */
    fun reliableAllowed(now:Long,lastRequest:Long,lastKeyOutput:Long,needsKey:Boolean,outstanding:Boolean,freshUsbChannel:Boolean=false):Boolean {
        // A newly opened USB video channel needs its own reference picture.
        // Caller still applies transportReady (including the pending-key guard
        // and minimum local-reset interval) and consumes this exception once.
        if(freshUsbChannel && needsKey && !outstanding)return true
        if(lastRequest>0L && now-lastRequest<(if(outstanding)750L else if(needsKey)300L else 750L))return false
        return needsKey || lastKeyOutput==Long.MIN_VALUE || now-lastKeyOutput>=500L
    }
    fun allowed(now:Long,lastRequest:Long,lastKeyOutput:Long,needsKey:Boolean,outstanding:Boolean,nativeUdp:Boolean,confirmedLoss:Boolean=false,pressure:Boolean=false,timing:FixedFpsPolicy.Idr=FixedFpsPolicy.FPS60.idr):Boolean {
        if(!nativeUdp)return now-lastRequest>=(if(outstanding)500L else 60L)
        // A new IDR can be the largest burst in the entire stream. During proven
        // pressure, coalesce both local and remote requests while the transport recovers.
        if(pressure && lastRequest>0L) {
            if(!needsKey && lastKeyOutput!=Long.MIN_VALUE && now-lastKeyOutput<timing.pressureConfirmMs)return false
            return now-lastRequest >= if(outstanding)timing.pressureRemoteMs else if(needsKey)timing.pressureNeedsKeyMs else timing.pressureConfirmMs
        }
        if(confirmedLoss && !outstanding) {
            if(!needsKey && lastKeyOutput!=Long.MIN_VALUE && now-lastKeyOutput<timing.confirmMs)return false
            return now-lastRequest>=if(needsKey)timing.localMs else timing.confirmMs
        }
        if(!needsKey && lastKeyOutput!=Long.MIN_VALUE && now-lastKeyOutput<timing.confirmMs)return false
        val minimum=if(outstanding)timing.confirmMs else if(needsKey)timing.localMs else timing.confirmMs
        return now-lastRequest>=minimum
    }
}
