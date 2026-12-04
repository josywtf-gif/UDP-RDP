package com.udprdp.common

/** W05-CODEC-RECOVERY-001: prefer the measured low-latency path when
 * recovering a Qualcomm AVC 1080p60 encoder on a 60 Hz display.
 * No per-frame work; unknown modes retain the previous fallback order. */
object EncoderFallbackPolicy {
    enum class Step { REDUCE_RATE_QP, SYNC, WITHOUT_VENDOR, REDUCE_FORMAT, FAIL }

    fun preserveVendor(codec:String,mime:String,shortEdge:Int,fps:Int,hz:Float?):Boolean =
        codec=="c2.qti.avc.encoder" && mime=="video/avc" && shortEdge==1080 && fps==60 &&
            hz!=null && hz.isFinite() && kotlin.math.abs(hz-60f)<=1f

    fun next(preferVendor:Boolean,failedWithVendor:Boolean,optionalRateOrQp:Boolean,async:Boolean,reduced:Boolean):Step {
        if(failedWithVendor && !preferVendor)return Step.WITHOUT_VENDOR
        if(optionalRateOrQp)return Step.REDUCE_RATE_QP
        if(failedWithVendor && preferVendor && async)return Step.SYNC
        if(failedWithVendor)return Step.WITHOUT_VENDOR
        if(async)return Step.SYNC
        return if(reduced)Step.FAIL else Step.REDUCE_FORMAT
    }

    // One existing no-picture retry: change API first when the known-good
    // extension was actually configured. Otherwise retain legacy fallback.
    fun disableVendorOnNoPicture(preferVendor:Boolean,vendorConfigured:Boolean,async:Boolean):Boolean =
        !(preferVendor && vendorConfigured && async)
}
