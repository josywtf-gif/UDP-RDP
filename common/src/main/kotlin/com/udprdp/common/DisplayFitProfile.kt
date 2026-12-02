package com.udprdp.common

/** Fixed 16:9 logical display profiles, independent of the current rotation.
 * Native/Quality maps to QHD only when fitting is enabled. */
data class DisplayFitProfile(val width:Int,val height:Int,val density:Int) {
    fun naturalSize(nativeWidth:Int,nativeHeight:Int):String =
        if(nativeWidth<nativeHeight) "${height}x${width}" else "${width}x${height}"

    fun matches(actualWidth:Int,actualHeight:Int,actualDensity:Int):Boolean =
        actualDensity==density && ((actualWidth==width && actualHeight==height) ||
            (actualWidth==height && actualHeight==width))

    companion object {
        fun fromShortEdge(shortEdge:Int):DisplayFitProfile = when(shortEdge) {
            720 -> DisplayFitProfile(1280,720,240)
            1080 -> DisplayFitProfile(1920,1080,360)
            0,1440 -> DisplayFitProfile(2560,1440,480)
            else -> error("Unsupported display resolution: $shortEdge")
        }
    }
}
