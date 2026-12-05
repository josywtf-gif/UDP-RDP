package com.udprdp.common

/** User-selected quality ceiling. Resolution indices are stable for existing
 * preferences: index 0 is native capture size, 1 is 1080p, 2 is 720p. */
enum class StreamQualityPreset(val label:String,val resolution:StreamResolution,val fps:Int,val mbps:Int) {
    SPEED("Скорость",StreamResolution.HD,60,6),
    BALANCE("Баланс",StreamResolution.FULL_HD,60,10),
    QUALITY("Качество",StreamResolution.NATIVE,30,14);

    val resolutionIndex:Int get()=resolution.ordinal
    val fpsIndex:Int get()=streamFps.indexOf(fps)

    companion object {
        val streamFps=listOf(30,60)
        fun normalizeFps(value:Int):Int = if(value==30)30 else 60
        fun normalizeFpsIndex(value:Int):Int = value.coerceIn(0,streamFps.lastIndex)
        // Migrate only exact old standard profiles, never an explicit custom choice.
        fun migrateBitrate(resolutionIndex:Int,fpsIndex:Int,mbps:Int,custom:Boolean):Int {
            if(custom)return mbps
            val preset=entries.firstOrNull { it.resolutionIndex==resolutionIndex && it.fpsIndex==fpsIndex }
            val previous=when(preset) {
                SPEED -> 8
                BALANCE -> 12
                QUALITY -> 16
                null -> return mbps
            }
            return if(mbps==previous)preset.mbps else mbps
        }
        // Explicit QHD uses the existing quality profile, like native 1440p fit.
        fun forResolution(resolution:StreamResolution):StreamQualityPreset =
            entries.firstOrNull { it.resolution==resolution } ?: QUALITY
    }
}
