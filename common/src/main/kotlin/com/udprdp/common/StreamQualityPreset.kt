package com.udprdp.common

/** Fixed user-selected quality, expressed as the long-edge cap and target FPS.
 * UI indices correspond to the resolution (1440,1080,720) and FPS
 * (30,60,90,120) selectors. No network-dependent policy. */
enum class StreamQualityPreset(val label:String,val longEdge:Int,val fps:Int,val mbps:Int) {
    SPEED("Скорость",720,60,8),
    BALANCE("Баланс",1080,60,12),
    QUALITY("Качество",1440,30,16);

    val resolutionIndex:Int get()=listOf(1440,1080,720).indexOf(longEdge)
    val fpsIndex:Int get()=listOf(30,60,90,120).indexOf(fps)
}
