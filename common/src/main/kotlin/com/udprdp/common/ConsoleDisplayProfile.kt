package com.udprdp.common

/** Fixed 16:9 logical display profiles. Native/Quality maps to QHD only
 * in console mode; the normal capture resolution policy is untouched. */
data class ConsoleDisplayProfile(val width:Int,val height:Int,val density:Int) {
    companion object {
        fun fromShortEdge(shortEdge:Int):ConsoleDisplayProfile = when(shortEdge) {
            720 -> ConsoleDisplayProfile(1280,720,240)
            1080 -> ConsoleDisplayProfile(1920,1080,360)
            0,1440 -> ConsoleDisplayProfile(2560,1440,480)
            else -> error("Unsupported console resolution: $shortEdge")
        }
    }
}
