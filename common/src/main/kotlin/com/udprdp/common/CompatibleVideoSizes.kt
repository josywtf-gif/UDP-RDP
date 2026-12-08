package com.udprdp.common

/** Bounded startup-only compatibility ladder. Never upscale, crop, reduce FPS
 * or change the configured bitrate. The receiver checks the exact offered modes. */
object CompatibleVideoSizes {
    fun codecOrder(preferred:String):List<String> =
        if(preferred=="video/hevc")listOf("video/hevc","video/avc") else listOf("video/avc","video/hevc")

    fun shortEdges(width:Int,height:Int,requestedShort:Int):List<Int> {
        require(width>0 && height>0 && requestedShort>0)
        val sourceShort=minOf(width,height)
        val sourceLong=maxOf(width,height)
        val top=minOf(requestedShort,sourceShort,(4096L*sourceShort/sourceLong).toInt())
        if(top<16)return emptyList()
        val floor=minOf(top,720)
        // Common decoder long-edge limits matter on tall phones. Test the
        // nearest aspect-preserving size at these limits before coarser steps.
        val longLimits=listOf(2160,2048,1920).map {
            (it.toLong()*sourceShort/sourceLong).toInt().coerceIn(floor,top)
        }
        val tiers=(listOf(100,98,95,90,85,80,75,70).map {
            maxOf(floor,top*it/100)
        }+longLimits+floor).distinct().sortedDescending()
        // Portrait and ultrawide sources may exceed a TV's long-edge limit
        // even at a 720px short edge. Reserve bounded startup offers for them.
        if(height<=width && sourceLong*9L<=sourceShort*16L)return tiers
        val fallback=listOf(1440,1080,720).map {
            (it.toLong()*sourceShort/sourceLong).toInt()
        }.filter { it in 16 until floor }.distinct()
        if(fallback.isEmpty())return tiers
        // Keep the original top mode, common long-edge limits and 720 tier.
        // At most 12 tiers * 2 codecs * 2 aligned sizes fit MAX_MODES.
        val anchors=(listOf(top,floor)+longLimits+fallback).distinct()
        return (anchors+tiers.filterNot { it in anchors }.take(12-anchors.size)).sortedDescending()
    }

    fun aligned(width:Int,height:Int,short:Int,widthAlignment:Int,heightAlignment:Int):List<StreamResolution.Dimensions> {
        require(width>0 && height>0 && short>0 && widthAlignment>0 && heightAlignment>0)
        val sourceShort=minOf(width,height)
        val target=minOf(short,sourceShort)
        fun size(wa:Int,ha:Int):StreamResolution.Dimensions {
            fun scale(value:Int,alignment:Int)=(value.toLong()*target/sourceShort).toInt()/alignment*alignment
            return StreamResolution.Dimensions(scale(width,wa),scale(height,ha))
        }
        // Android codec alignment values are powers of two. A second candidate
        // at common 16-pixel alignment also accommodates stricter TV decoders.
        return listOf(size(widthAlignment,heightAlignment),
            size(maxOf(16,widthAlignment),maxOf(16,heightAlignment))).distinct()
    }
}
