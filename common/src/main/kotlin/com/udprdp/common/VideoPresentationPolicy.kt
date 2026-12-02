package com.udprdp.common

/** Codec input timestamps and Surface deadlines belong to the receiver clock.
 * The original sender PTS remains in frame metadata for cadence/latency. */
object VideoPresentationPolicy {
    /** Accept 59.94/60 Hz and integer multiples such as 120 Hz, but
     * never select 50 Hz for a 60 FPS stream. */
    fun matchesRefresh(fps:Int,hz:Float):Boolean {
        if(fps<=0 || !hz.isFinite() || hz<=0f)return false
        val ratio=hz/fps
        val multiple=kotlin.math.round(ratio)
        return multiple>=1f && kotlin.math.abs(ratio-multiple)<=multiple*0.005f
    }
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
