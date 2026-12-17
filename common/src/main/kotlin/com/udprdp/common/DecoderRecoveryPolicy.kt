package com.udprdp.common

/** Only a verified closed IDR with identical configuration can recover a
 * network hole without flushing an already healthy decoder. Epoch changes,
 * opaque framing, CRA and actual input failures retain the conservative path. */
object DecoderRecoveryPolicy {
    fun needsFlush(epochChanged:Boolean,networkResync:Boolean,closedIdr:Boolean,
                   config:ByteArray,installed:ByteArray,compatibility:Boolean):Boolean =
        epochChanged || (networkResync && (compatibility || !closedIdr ||
            config.isEmpty() || !config.contentEquals(installed)))
    /** A runtime Wi-Fi fallback must not become the default for a fresh low-latency session. */
    fun preferCachedMode(nativeWifi:Boolean,lowRequested:Boolean,compatibility:Boolean,runtimeFallback:Boolean,cachedMode:String?):Boolean =
        !(nativeWifi && lowRequested && !compatibility && !runtimeFallback && cachedMode=="no-low-latency")
    fun inputHint(width:Int,height:Int,large:Boolean):Int =
        if(large)VideoBufferPool.MAX_FRAME else maxOf(1024*1024,width*height)
    /** VSync is useful for stable film cadence only. The caller still enforces
     * the original time budget and falls back on stale/missing phase. */
    fun filmPhase(estimatedFps:Float,refreshHz:Float,phaseNs:Long):Long =
        if(estimatedFps in 23f..31f && refreshHz.isFinite() && refreshHz>=estimatedFps*1.5f)phaseNs else 0L
}
