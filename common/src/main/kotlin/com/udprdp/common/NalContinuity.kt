package com.udprdp.common

import java.nio.ByteBuffer

/** Recognize Annex-B or four-byte length-prefixed NALs. Opaque vendor framing
 * is not rejected merely because the parser cannot recognize it. */
object NalContinuity {
    enum class Result { VALID, INVALID, UNKNOWN }
    private fun types(mime:String,b:ByteBuffer):Set<Int>? {
        val end=b.limit();val start=b.position()
        if(start>=end)return emptySet()
        fun prefix(i:Int):Int = when {
            i+3<=end && b.get(i)==0.toByte() && b.get(i+1)==0.toByte() && b.get(i+2)==1.toByte()->3
            i+4<=end && b.get(i)==0.toByte() && b.get(i+1)==0.toByte() && b.get(i+2)==0.toByte() && b.get(i+3)==1.toByte()->4
            else->0
        }
        val found=HashSet<Int>()
        fun nal(i:Int,n:Int) {
            if(n<=0 || (mime=="video/hevc" && n<2))return
            val h=b.get(i).toInt() and 255
            found.add(if(mime=="video/hevc")(h shr 1) and 63 else h and 31)
        }
        if(prefix(start)>0){
            var i=start
            while(i<end){
                val k=prefix(i)
                if(k==0){i++;continue}
                val first=i+k
                i=first
                while(i<end && prefix(i)==0)i++
                nal(first,i-first)
            }
        } else {
            var i=start
            while(i+4<=end){
                val n=b.getInt(i)
                if(n<=0||n>end-i-4)return null
                nal(i+4,n);i+=4+n
            }
            if(i!=end)return null
        }
        return found
    }
    fun randomAccess(mime:String, data:ByteBuffer):Result {
        val found=types(mime,data) ?: return Result.UNKNOWN
        return if(found.any{if(mime=="video/hevc")it in 16..21 else it==5})Result.VALID else Result.INVALID
    }
    private fun closed(mime:String,picture:Set<Int>) =
        picture.any{if(mime=="video/hevc")it==19 || it==20 else it==5}
    fun closedIdr(mime:String,data:ByteBuffer):Boolean =
        types(mime,data)?.let { closed(mime,it) }==true
    enum class Key { INVALID, OTHER, CLOSED_IDR }
    fun inspectKey(mime:String,data:ByteBuffer,config:ByteArray):Key {
        val picture=types(mime,data) ?: return Key.OTHER
        if(!picture.any{if(mime=="video/hevc")it in 16..21 else it==5})return Key.INVALID
        val csd=types(mime,ByteBuffer.wrap(config))
        val needed=if(mime=="video/hevc")setOf(32,33,34) else setOf(7,8)
        if(csd!=null && !needed.all { it in picture || it in csd })return Key.INVALID
        return if(closed(mime,picture))Key.CLOSED_IDR else Key.OTHER
    }
    fun usable(mime:String,data:ByteBuffer,config:ByteArray):Boolean =
        inspectKey(mime,data,config)!=Key.INVALID
}
