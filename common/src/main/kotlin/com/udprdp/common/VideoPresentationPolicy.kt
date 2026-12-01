package com.udprdp.common

/** Codec input timestamps and Surface deadlines belong to the receiver clock.
 * The original sender PTS remains in frame metadata for cadence/latency. */
object VideoPresentationPolicy {
    fun decoderPts(previousUs:Long,sourceUs:Long,arrivalNs:Long,nativeUdp:Boolean):Long {
        val candidate=if(nativeUdp || sourceUs<=0L) arrivalNs/1000L else sourceUs
        return maxOf(previousUs+1L,candidate)
    }

    /** Silence is a hint, not proof of a black screen. Ignore absent vendor
     * callbacks, static sources and ordinary batched callback delivery. */
    fun callbackSilent(nowMs:Long,callbackMs:Long,releaseMs:Long,rxMs:Long):Boolean =
        callbackMs>0L && nowMs-callbackMs>=3000L &&
            releaseMs>callbackMs && rxMs>callbackMs &&
            nowMs-releaseMs in 0L..500L && nowMs-rxMs in 0L..500L
}
