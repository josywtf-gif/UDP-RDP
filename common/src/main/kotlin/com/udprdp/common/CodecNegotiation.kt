package com.udprdp.common

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/** Exact dimensions and frame rate, not independent maxima from MediaCodec. */
data class VideoMode(val mime:String,val width:Int,val height:Int,val fps:Int) {
    /** Startup-only Surface encoder throttle, separate from the negotiated FPS. */
    val encoderMaxFps:Float get()=if(fps==60)70f else fps.toFloat()+1f
    /** W05-FPS-001: measured Qualcomm Surface path only. Unknown refresh or
     * unverified codec/configuration retains the existing startup throttle. */
    fun encoderMaxFpsForSource(codecName:String,physicalHz:Float?,vendorLowLatency:Boolean,async:Boolean):Float {
        if(!vendorLowLatency || !async || physicalHz==null || !physicalHz.isFinite())return encoderMaxFps
        val hz60=kotlin.math.abs(physicalHz-60f)<=1f
        val hz120=kotlin.math.abs(physicalHz-120f)<=1f
        if(codecName=="c2.qti.avc.encoder" && mime=="video/avc") {
            if(fps==30 && (hz60 || hz120))return 30f
            if(fps==60 && hz120)return 60f
        }
        if(codecName=="c2.qti.hevc.encoder" && mime=="video/hevc" && fps==60 && hz120)return 60f
        return encoderMaxFps
    }
    /** W05-SOURCE-RATE-001: candidate only for the existing measured CAP60
     * Qualcomm AVC 1080p60 / 120 Hz async vendor path. Operating rate is a
     * resource hint, not a second FPS throttle. Other profiles are unchanged. */
    fun encoderOperatingRateForSource(codecName:String,physicalHz:Float?,vendorLowLatency:Boolean,async:Boolean,baseline:Int):Int =
        if(baseline==90 && fps==60 && minOf(width,height)==1080 && mime=="video/avc" &&
            codecName=="c2.qti.avc.encoder" &&
            encoderMaxFpsForSource(codecName,physicalHz,vendorLowLatency,async)==60f) fps else baseline
    fun json()=JSONArray().put(if(mime=="video/avc") 0 else 1).put(width).put(height).put(fps)
    companion object {
        fun from(a:JSONArray?):VideoMode? {
            if(a==null || a.length()!=4)return null
            val mime=when(a.optInt(0,-1)){0->"video/avc";1->"video/hevc";else->return null}
            val w=a.optInt(1);val h=a.optInt(2);val fps=a.optInt(3)
            return VideoMode(mime,w,h,fps).takeIf { w in 16..4096 && h in 16..4096 && fps in StreamQualityPreset.streamFps }
        }
    }
}
object CodecNegotiation {
    const val SCHEMA=1
    const val MAX_MODES=48
    /** API 26–28 have no hardware/software flags or alias canonical name.
     * Vendor OMX/C2 names are a best-effort hint; actual decoder setup still
     * has to succeed. Never treat known software codecs as hardware. */
    fun legacyHardwareName(name:String):Boolean {
        val n=name.lowercase(java.util.Locale.ROOT)
        return (n.startsWith("omx.") || n.startsWith("c2.")) &&
            !n.startsWith("omx.google.") && !n.startsWith("omx.ffmpeg.") &&
            !(n.startsWith("omx.sec.") && ".sw." in n) &&
            n!="omx.qcom.video.decoder.hevcswvdec" &&
            !n.startsWith("c2.android.") && !n.startsWith("c2.google.") &&
            !n.startsWith("c2.ffmpeg.") && !n.startsWith("omx.pv.")
    }
    fun isHardware(info:MediaCodecInfo):Boolean =
        if(Build.VERSION.SDK_INT>=29)info.isHardwareAccelerated && !info.isSoftwareOnly else legacyHardwareName(info.name)
    fun canonicalName(info:MediaCodecInfo):String =
        if(Build.VERSION.SDK_INT>=29)info.canonicalName else info.name
    fun hardware(encoder:Boolean):List<MediaCodecInfo> =
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter {
            it.isEncoder==encoder && isHardware(it)
        }.distinctBy { canonicalName(it) }
    fun supports(info:MediaCodecInfo,mode:VideoMode):Boolean = runCatching {
        info.supportedTypes.any { it.equals(mode.mime,true) } &&
            info.getCapabilitiesForType(mode.mime).videoCapabilities.areSizeAndRateSupported(mode.width,mode.height,mode.fps.toDouble())
    }.getOrDefault(false)
    /** Performance points are an optional vendor hint, never a compatibility gate.
     * Rank covered modes first; absent/empty points must not exclude hardware. */
    fun performanceScore(info:MediaCodecInfo,mode:VideoMode):Int = runCatching {
        if(!info.supportedTypes.any { it.equals(mode.mime,true) })return@runCatching -2
        if(Build.VERSION.SDK_INT<29)return@runCatching 0
        val points=info.getCapabilitiesForType(mode.mime).videoCapabilities.supportedPerformancePoints
        if(points.isNullOrEmpty())0
        else if(points.any { it.covers(MediaCodecInfo.VideoCapabilities.PerformancePoint(mode.width,mode.height,mode.fps)) })1
        else -1
    }.getOrDefault(0)

    fun answer(request:JSONObject,decoders:List<MediaCodecInfo>):JSONObject {
        val modes=request.optJSONArray("modes")
        val accepted=JSONArray()
        if(modes!=null)for(index in 0 until minOf(modes.length(),MAX_MODES)) {
            val mode=VideoMode.from(modes.optJSONArray(index)) ?: continue
            if(decoders.any { supports(it,mode) })accepted.put(index)
        }
        return JSONObject().put("wire",Wire.VERSION).put("capSchema",SCHEMA)
            .put("nonce",request.optString("nonce")).put("accepted",accepted)
    }

    /** Wireless startup uses the same size gate as Playback. Prefer modes
     * whose FPS is advertised, but let actual decoder startup verify FPS when
     * the vendor publishes incomplete rate capabilities. Never guess a size. */
    fun answerWireless(request:JSONObject,decoders:List<MediaCodecInfo>):JSONObject {
        val modes=request.optJSONArray("modes")
        val exact=JSONArray()
        val sizeOnly=JSONArray()
        // Read vendor capabilities once per MIME, not once per candidate.
        val capabilities=listOf("video/avc","video/hevc").associateWith { mime ->
            decoders.mapNotNull { info ->
                runCatching { info.getCapabilitiesForType(mime).videoCapabilities }.getOrNull()
            }
        }
        if(modes!=null)for(index in 0 until minOf(modes.length(),MAX_MODES)) {
            val mode=VideoMode.from(modes.optJSONArray(index)) ?: continue
            val supported=capabilities[mode.mime].orEmpty().filter {
                runCatching { it.isSizeSupported(mode.width,mode.height) }.getOrDefault(false)
            }
            if(supported.isEmpty())continue
            if(supported.any {
                runCatching { it.areSizeAndRateSupported(mode.width,mode.height,mode.fps.toDouble()) }.getOrDefault(false)
            })exact.put(index) else sizeOnly.put(index)
        }
        val fallback=exact.length()==0 && sizeOnly.length()>0
        return JSONObject().put("wire",Wire.VERSION).put("capSchema",SCHEMA)
            .put("nonce",request.optString("nonce")).put("accepted",if(fallback)sizeOnly else exact)
            .put("match",if(fallback)"size_only" else "exact")
    }

}
