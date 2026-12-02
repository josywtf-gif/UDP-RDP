package com.udprdp.common

import kotlin.math.min

/** Scale by the shorter source dimension, not the longer one. Native means
 * no scaling. Round down only for codec alignment; never upscale or crop. */
enum class StreamResolution(val label:String,val shortEdge:Int) {
    NATIVE("Родное разрешение",0),
    FULL_HD("1080p",1080),
    HD("720p",720),
    QHD("1440p",1440);

    data class Dimensions(val width:Int,val height:Int)

    fun dimensions(sourceWidth:Int,sourceHeight:Int,widthAlignment:Int=1,heightAlignment:Int=1):Dimensions {
        require(sourceWidth>0 && sourceHeight>0 && widthAlignment>0 && heightAlignment>0)
        val short=min(sourceWidth,sourceHeight)
        val target=if(shortEdge==0)short else min(short,shortEdge)
        // Integer arithmetic preserves the exact short edge and avoids
        // floating point errors at codec alignment boundaries.
        fun scaled(value:Int,alignment:Int):Int {
            val pixels=(value.toLong()*target/short).toInt()
            return pixels/alignment*alignment
        }
        return Dimensions(scaled(sourceWidth,widthAlignment),scaled(sourceHeight,heightAlignment))
    }

    companion object {
        fun fromShortEdge(shortEdge:Int):StreamResolution =
            entries.firstOrNull{it.shortEdge==shortEdge} ?: error("Неизвестное разрешение: $shortEdge")
    }
}
