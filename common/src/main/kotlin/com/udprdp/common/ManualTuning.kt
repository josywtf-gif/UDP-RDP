package com.udprdp.common

/** Explicit custom-only overrides. Zero retains the existing device/profile policy. */
object ManualTuning {
    /** Stable preference namespace: only the requested resolution and FPS select it. */
    data class Profile(val resolution:StreamResolution,val fps:Int) {
        val resolutionIndex:Int get()=resolution.ordinal
        val fpsIndex:Int get()=StreamQualityPreset.streamFps.indexOf(fps)
        fun key(setting:String):String="custom_profile_v1_${resolution.name}_${fps}_$setting"
    }
    fun profile(resolutionIndex:Int,fpsIndex:Int):Profile = Profile(
        StreamResolution.entries[resolutionIndex.coerceIn(0,StreamResolution.entries.lastIndex)],
        StreamQualityPreset.streamFps[StreamQualityPreset.normalizeFpsIndex(fpsIndex)])
    fun isProfileSetting(id:String):Boolean=id!="resolution" && id!="fps"
    val rates=(30..120).toList()
    val audioTargets=(15..40).toList()
    val deltaPacingRates=(12..120).toList()
    fun deltaPacing(value:Int):Int = value.takeIf { it in deltaPacingRates } ?: AUTO
    // Nominal fast-path rates, excluding deadline floors and congestion reductions.
    fun deltaPacingReference(mbps:Int,large:Boolean):Int =
        (if(large && mbps<=16) (mbps*5).coerceAtMost(60)
         else if(mbps<=16) mbps*3 else minOf(mbps*4,maxOf(60,mbps*2))).coerceIn(12,120)
    const val AUTO=0
    const val OFF=-1
    fun rate(value:Int,fps:Int):Int = value.takeIf { FixedFpsPolicy.forFps(fps)!=null && it>=fps && it in rates } ?: AUTO
    fun defaultEncoderCap(fps:Int):Int = FixedFpsPolicy.forFps(fps)?.codec?.cap?.toInt() ?: fps+1
    fun defaultEncoderRate(fps:Int):Int = preferredOperatingRate(fps,false,true)
    fun audioTarget(value:Int):Int = value.takeIf { it in audioTargets } ?: AUTO
    fun switchMode(value:Int):Int = if(value==OFF)OFF else AUTO
    fun forPreset(custom:Boolean,value:Int,defaultValue:Int=AUTO):Int = if(custom)value else defaultValue
    // AUTO is a persisted policy, never a position on the numeric scale.
    fun displayedValue(requested:Int,reference:Int,manualEnabled:Boolean=true):Int =
        if(requested==AUTO || !manualEnabled)reference else requested
    // Numeric controls step by one unit. Auto/off is a distinct policy, not a number.
    fun stepValue(values:List<Int>,current:Int,reference:Int,direction:Int):Int {
        val first=values.first { it>0 }
        val last=values.last { it>0 }
        val start=if(current>0)current else reference
        return (start+direction.coerceIn(-1,1)).coerceIn(first,last)
    }
    fun preferredOperatingRate(fps:Int,headroom:Boolean,lowLatencyPath:Boolean):Int =
        if(headroom)(FixedFpsPolicy.forFps(fps)?.codec?.headroomRate ?: fps*2)
        else if(lowLatencyPath)(FixedFpsPolicy.forFps(fps)?.codec?.lowLatencyRate ?: fps*3/2) else fps
}
