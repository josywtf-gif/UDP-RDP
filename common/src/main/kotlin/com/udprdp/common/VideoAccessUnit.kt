package com.udprdp.common

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A compressed access unit owns its receive buffer until the decoder has
 * copied it into MediaCodec. Slices never outlive this owner. */
class VideoAccessUnit(val id:Int,val flags:Int,val ptsUs:Long,val encodeUs:Int,
                      val data:ByteBuffer,private val lease:VideoBufferPool.Lease?=null,val assemblyAgeUs:Long=0L):AutoCloseable {
    data class KeyParts(val config:ByteArray,val picture:ByteBuffer)
    fun keyParts():KeyParts? {
        val b=data.duplicate().order(ByteOrder.BIG_ENDIAN)
        if(b.remaining()<5)return null
        val size=b.int
        if(size<0||size>=b.remaining())return null
        val config=ByteArray(size);b.get(config)
        return KeyParts(config,b.slice())
    }
    override fun close(){lease?.close()}
    companion object {
        fun legacy(frame:Frame)=VideoAccessUnit(frame.id,frame.flags,frame.ptsUs,frame.encodeUs,ByteBuffer.wrap(frame.bytes))
    }
}
