package com.udprdp.common

/** 16:9 logical display profiles, independent of the current rotation.
 * Native/Quality uses up to QHD without exceeding the physical display. */
data class DisplayFitProfile(val width:Int,val height:Int,val density:Int) {
    fun naturalSize(nativeWidth:Int,nativeHeight:Int):String =
        if(nativeWidth<nativeHeight) "${height}x${width}" else "${width}x${height}"

    fun matches(actualWidth:Int,actualHeight:Int,actualDensity:Int):Boolean =
        actualDensity==density && ((actualWidth==width && actualHeight==height) ||
            (actualWidth==height && actualHeight==width))

    companion object {
        fun fromShortEdge(shortEdge:Int,nativeWidth:Int=2560,nativeHeight:Int=1440):DisplayFitProfile = when(shortEdge) {
            720 -> DisplayFitProfile(1280,720,240)
            1080 -> DisplayFitProfile(1920,1080,360)
            0,1440 -> {
                require(nativeWidth>0 && nativeHeight>0)
                val long=maxOf(nativeWidth,nativeHeight)
                val short=minOf(nativeWidth,nativeHeight)
                // Largest exact 16:9 with even codec dimensions, capped at QHD.
                val units=minOf(long/16,short/9,160)/2*2
                require(units>0)
                DisplayFitProfile(units*16,units*9,units*3)
            }
            else -> error("Unsupported display resolution: $shortEdge")
        }
    }
}
