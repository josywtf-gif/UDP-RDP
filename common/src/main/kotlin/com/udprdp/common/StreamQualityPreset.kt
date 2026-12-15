package com.udprdp.common

/** User-selected quality ceiling. Resolution indices are stable for existing
 * preferences: index 0 is native capture size, 1 is 1080p, 2 is 720p. */
enum class StreamQualityPreset(val label:String,val resolution:StreamResolution,val fps:Int,val mbps:Int) {
    SPEED("Скорость",StreamResolution.HD,60,6),
    BALANCE("Баланс",StreamResolution.FULL_HD,60,10),
    QUALITY("Качество",StreamResolution.NATIVE,30,12);

    val wifiMbps:Int get()=when(this){SPEED->7;BALANCE->10;QUALITY->14}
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
            return if(mbps==previous || (preset==QUALITY && mbps==14))preset.mbps else mbps
        }
        // Explicit QHD uses the existing quality profile, like native 1440p fit.
        fun forResolution(resolution:StreamResolution):StreamQualityPreset =
            entries.firstOrNull { it.resolution==resolution } ?: QUALITY

        /** One rule for every resolution and FPS. The caller validates the selected
         * target against the codec; the floor may be higher if the codec requires it. */
        fun wifiBitrateRange(selected:Int,codecMin:Int=2_000_000):IntRange =
            maxOf(2_000_000,codecMin,selected-2_000_000).coerceAtMost(selected)..selected

        /** Default for a new/reset custom profile; native retains the QHD policy. */
        fun defaultBitrate(resolution:StreamResolution,fps:Int):Int = when(forResolution(resolution)) {
            SPEED -> if(normalizeFps(fps)==30)4 else SPEED.mbps
            BALANCE -> if(normalizeFps(fps)==30)7 else BALANCE.mbps
            QUALITY -> if(normalizeFps(fps)==30)QUALITY.mbps else 18
        }
    }
}
