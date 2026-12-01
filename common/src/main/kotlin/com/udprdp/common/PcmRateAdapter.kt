package com.udprdp.common

/** Small fractional-rate fallback when AudioTrack refuses playback-rate changes.
 * Linear interpolation on stereo PCM, with preallocated caller-owned output.
 * Rate correction is deliberately limited to +/- 0.5%. */
class PcmRateAdapter {
    private var remainder=0L
    fun reset(){remainder=0}
    fun convert(input:ByteArray,output:ByteArray,rate:Int):Int {
        val frames=input.size/4
        val r=rate.coerceIn(47760,48240)
        val scaled=frames*48000L+remainder
        val n=(scaled/r).toInt()
        remainder=scaled%r
        require(output.size>=n*4)
        if(n==frames){input.copyInto(output);return input.size}
        for(i in 0 until n) {
            val pos=i.toLong()*(frames-1)*65536/maxOf(1,n-1)
            val a=(pos/65536).toInt();val b=minOf(a+1,frames-1);val f=(pos%65536).toInt()
            for(ch in 0..1) {
                val left=AudioPcmFade.sample(input,a*4+ch*2)
                val right=AudioPcmFade.sample(input,b*4+ch*2)
                val v=left+((right-left).toLong()*f/65536).toInt()
                val j=i*4+ch*2;output[j]=v.toByte();output[j+1]=(v shr 8).toByte()
            }
        }
        return n*4
    }
}
