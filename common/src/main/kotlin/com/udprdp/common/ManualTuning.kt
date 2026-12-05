package com.udprdp.common

/** Explicit custom-only overrides. Zero retains the existing device/profile policy. */
object ManualTuning {
    val rates=(60..120).toList()
    val qpValues=(18..32).toList()
    val audioTargets=(15..40).toList()
    const val AUTO=0
    const val OFF=-1
    fun rate(value:Int,fps:Int):Int = value.takeIf { fps==60 && it in rates } ?: AUTO
    fun qp(value:Int):Int = value.takeIf { it==OFF || it in qpValues } ?: AUTO
    // Keep AUTO/OFF and existing standard capability behavior unchanged.
    fun useVendorQp(value:Int,standardSupported:Boolean,vendorSupported:Boolean):Boolean =
        qp(value)>0 && !standardSupported && vendorSupported
    fun audioTarget(value:Int):Int = value.takeIf { it in audioTargets } ?: AUTO
    fun switchMode(value:Int):Int = if(value==OFF)OFF else AUTO
    fun forPreset(custom:Boolean,value:Int):Int = if(custom)value else AUTO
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
