package com.udprdp.common

/** A 1 ms stereo PCM16 crossfade at discontinuities, not a resampler. */
object AudioPcmFade {
    fun sample(bytes:ByteArray,index:Int):Int =
        ((bytes[index].toInt() and 255) or (bytes[index+1].toInt() shl 8)).toShort().toInt()
    private fun write(bytes:ByteArray,index:Int,value:Int) {
        bytes[index]=value.toByte();bytes[index+1]=(value shr 8).toByte()
    }
    fun blend(bytes:ByteArray,offset:Int,length:Int,left:Int,right:Int) {
        val frames=minOf(48,length/4)
        for(i in 0 until frames) {
            val at=offset+i*4
            val weight=i+1
            write(bytes,at,(left*(frames-weight)+sample(bytes,at)*weight)/frames)
            write(bytes,at+2,(right*(frames-weight)+sample(bytes,at+2)*weight)/frames)
        }
    }
}
