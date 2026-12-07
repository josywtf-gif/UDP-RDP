package com.udprdp.common

/** Explicit custom-only overrides. Zero retains the existing device/profile policy. */
object ManualTuning {
    val rates=(60..120).toList()
    val audioTargets=(15..40).toList()
    val deltaPacingRates=(12..120).toList()
    fun deltaPacing(value:Int):Int = value.takeIf { it in deltaPacingRates } ?: AUTO
    // Nominal fast-path rates, excluding deadline floors and congestion reductions.
    fun deltaPacingReference(mbps:Int,large:Boolean):Int =
        (if(large && mbps<=16) (mbps*5).coerceAtMost(60)
         else if(mbps<=16) mbps*3 else minOf(mbps*4,maxOf(60,mbps*2))).coerceIn(12,120)
    const val AUTO=0
    const val OFF=-1
    fun rate(value:Int,fps:Int):Int = value.takeIf { fps==60 && it in rates } ?: AUTO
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
        if(headroom)fps*2 else if(lowLatencyPath)fps*3/2 else fps
}
