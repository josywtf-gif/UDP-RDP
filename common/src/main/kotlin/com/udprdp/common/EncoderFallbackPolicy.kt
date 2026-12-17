package com.udprdp.common

/** W05-CODEC-RECOVERY-001: prefer the measured low-latency path when
 * recovering a Qualcomm AVC 1080p60 encoder on a 60 Hz display.
 * No per-frame work; unknown modes retain the previous fallback order. */
object EncoderFallbackPolicy {
    enum class Step { REDUCE_RATE_QP, SYNC, WITHOUT_VENDOR, REDUCE_FORMAT, FAIL }

    // Append only: preserve persisted spinner indices. Default is on demand.
    private val keyIntervals=listOf(.5f,1f,2f,5f,10f,20f,30f,60f,-1f)
    const val DEFAULT_KEY_INTERVAL_SELECTION=8
    fun keyIntervalForSelection(index:Int):Float=keyIntervals.getOrElse(index){10f}
    fun keyInterval(requested:Float,rejected:Boolean):Float =
        if(requested==-1f && rejected)10f else requested

    // Optional native Wi-Fi idle-frame repeat hint; the platform may limit repetitions.
    fun staticRepeatUs(transport:String?,usb:Boolean,fps:Int):Long =
        if(!usb && transport=="native" && fps in listOf(30,60))(1_000_000L+fps/2)/fps else 0L

    // Diagnostics-32: the standard P-only floor was observed even without advertised qp-bounds.
    // Do not assume the same behavior on another codec or in VBR.
    fun pMin24Eligible(codec:String,mime:String,fps:Int,api:Int,cbr:Boolean):Boolean =
        api>=31 && codec=="c2.qti.avc.encoder" && mime=="video/avc" && cbr && FixedFpsPolicy.forFps(fps)!=null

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
