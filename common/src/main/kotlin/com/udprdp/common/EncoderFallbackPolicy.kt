package com.udprdp.common

/** W05-CODEC-RECOVERY-001: prefer the measured low-latency path when
 * recovering a Qualcomm AVC 1080p60 encoder on a 60 Hz display.
 * No per-frame work; unknown modes retain the previous fallback order. */
object EncoderFallbackPolicy {
    enum class Step { REDUCE_RATE_QP, SYNC, WITHOUT_VENDOR, REDUCE_FORMAT, FAIL }

    // Append only: existing persisted spinner indices and preset defaults stay valid.
    private val keyIntervals=listOf(.5f,1f,2f,5f,10f,20f,30f,60f,-1f)
    fun keyIntervalForSelection(index:Int):Float=keyIntervals.getOrElse(index){10f}
    fun keyInterval(requested:Float,rejected:Boolean):Float =
        if(requested==-1f && rejected)10f else requested

    fun preserveVendor(codec:String,mime:String,shortEdge:Int,fps:Int,hz:Float?):Boolean =
        codec=="c2.qti.avc.encoder" && mime=="video/avc" && shortEdge==1080 && fps==60 &&
            hz!=null && hz.isFinite() && kotlin.math.abs(hz-60f)<=1f

    // Restrict the P-picture hint to the measured Wi-Fi profile, not USB or other FPS/quality presets.
    fun pQpProfile(measured:Boolean,transport:String?,usb:Boolean,cbr:Boolean,bitrate:Int,qpGuard:Boolean):Boolean =
        measured && transport=="native" && !usb && cbr && bitrate==10_000_000 && qpGuard

    const val P_QP_VENDOR="vendor.qti-ext-enc-qp-range.qp-p-min"
    fun pQpKey(eligible:Boolean,standard:Boolean,vendorInteger:Boolean):String? = when {
        !eligible -> null
        standard -> "video-qp-p-min"
        vendorInteger -> P_QP_VENDOR
        else -> null
    }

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
