package com.udprdp.common

import java.nio.ByteBuffer
import java.io.ByteArrayOutputStream

/** Merge parameter-set updates without dropping an SPS/PPS/VPS that was sent
 * in another codec output. Recognized NALs use Annex-B; opaque vendor blobs
 * retain their original framing. This runs only on codec config changes. */
class CodecConfigCache(private val currentMime:String) {
    private val sets=linkedMapOf<Int,List<ByteArray>>()
    private var opaque=ByteArray(0)
    private val required=if(currentMime=="video/hevc") listOf(32,33,34) else listOf(7,8)
    fun reset(){sets.clear();opaque=ByteArray(0)}
    private fun type(nal:ByteArray):Int {
        if(nal.isEmpty() || (currentMime=="video/hevc" && nal.size<2))return -1
        val h=nal[0].toInt() and 255
        return if(currentMime=="video/hevc")(h shr 1) and 63 else h and 31
    }
    private fun split(bytes:ByteArray):List<ByteArray>? {
        fun start(i:Int):Int=when{
            i+4<=bytes.size && bytes[i]==0.toByte() && bytes[i+1]==0.toByte() && bytes[i+2]==0.toByte() && bytes[i+3]==1.toByte()->4
            i+3<=bytes.size && bytes[i]==0.toByte() && bytes[i+1]==0.toByte() && bytes[i+2]==1.toByte()->3
            else->0
        }
        val result=ArrayList<ByteArray>()
        if(start(0)>0){
            var i=0
            while(i<bytes.size){
                val p=start(i)
                if(p==0)return null
                val from=i+p;i=from
                while(i<bytes.size && start(i)==0)i++
                if(i==from)return null
                result.add(bytes.copyOfRange(from,i))
            }
        } else {
            val b=ByteBuffer.wrap(bytes)
            while(b.remaining()>=4){
                val n=b.int
                if(n<=0 || n>b.remaining())return null
                result.add(ByteArray(n).also{b.get(it)})
            }
            if(b.hasRemaining())return null
        }
        return result.takeIf{it.isNotEmpty()}
    }
    // Normalize the standard AVC/HEVC decoder configuration records as well.
    private fun decoderRecord(bytes:ByteArray):List<ByteArray>? = runCatching {
        if(bytes.isEmpty() || bytes[0]!=1.toByte())return null
        val b=ByteBuffer.wrap(bytes)
        val result=ArrayList<ByteArray>()
        fun readNals(count:Int){
            repeat(count){
                val n=b.short.toInt() and 0xffff
                require(n>0 && n<=b.remaining())
                result.add(ByteArray(n).also{b.get(it)})
            }
        }
        if(currentMime=="video/hevc"){
            if(bytes.size<23)return null
            b.position(22)
            repeat(b.get().toInt() and 255){b.get();readNals(b.short.toInt() and 0xffff)}
        }else{
            if(bytes.size<7)return null
            b.position(5);readNals(b.get().toInt() and 31);readNals(b.get().toInt() and 255)
        }
        result.takeIf{it.isNotEmpty()}
    }.getOrNull()
    fun offer(bytes:ByteArray) {
        if(bytes.isEmpty() || bytes.size>256*1024)return
        val nals=split(bytes) ?: decoderRecord(bytes) ?: if(type(bytes) in required)listOf(bytes.copyOf()) else null
        if(nals==null || nals.none{type(it) in required}){
            // Preserve split opaque CSD fragments until a complete recognized
            // config is available, and bound pathological vendor output.
            if(bytes.size<=256*1024 && !opaque.contentEquals(bytes) && opaque.size+bytes.size<=256*1024)opaque+=bytes
            return
        }
        for((type,group) in nals.groupBy{type(it)})if(type in required)sets[type]=group
    }
    fun bytes():ByteArray {
        if(!required.all{sets.containsKey(it)} && opaque.isNotEmpty())return opaque.copyOf()
        val out=ByteArrayOutputStream()
        for(type in required)for(nal in sets[type].orEmpty()){
            out.write(byteArrayOf(0,0,0,1));out.write(nal)
        }
        return out.toByteArray()
    }
}
