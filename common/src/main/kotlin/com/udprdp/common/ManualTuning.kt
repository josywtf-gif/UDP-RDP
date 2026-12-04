package com.udprdp.common

/** Explicit custom-only overrides. Zero retains the existing device/profile policy. */
object ManualTuning {
    val rates=(60..120 step 5).toList()
    val qpValues=(18..32 step 2).toList()
    val audioTargets=(15..40 step 5).toList()
    const val AUTO=0
    const val OFF=-1
    fun rate(value:Int,fps:Int):Int = value.takeIf { fps>=60 && it>=fps && it in rates } ?: AUTO
    fun qp(value:Int):Int = value.takeIf { it==OFF || it in qpValues } ?: AUTO
    fun audioTarget(value:Int):Int = value.takeIf { it in audioTargets } ?: AUTO
    fun switchMode(value:Int):Int = if(value==OFF)OFF else AUTO
    fun forPreset(custom:Boolean,value:Int):Int = if(custom)value else AUTO
}
