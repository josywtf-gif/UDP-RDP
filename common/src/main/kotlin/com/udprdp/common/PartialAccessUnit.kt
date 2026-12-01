package com.udprdp.common

import java.nio.ByteBuffer
import java.io.ByteArrayOutputStream

/** Partial codec output is exceptional. Ordinary access units stay zero-copy
 * until their existing direct-buffer copy; only split AUs allocate here. */
class PartialAccessUnit(private val limit:Int) {
    sealed class Result {
        object Pending:Result()
        object Rejected:Result()
        data class Complete(val data:ByteBuffer,val flags:Int):Result()
    }
    private var buffer:ByteArrayOutputStream?=null
    private var pts=0L
    private var combinedFlags=0
    val active:Boolean get()=buffer!=null
    fun reset(){buffer=null;pts=0L;combinedFlags=0}
    fun accept(data:ByteBuffer,ptsUs:Long,flags:Int,partialFlag:Int):Result {
        if(buffer==null){
            if(flags and partialFlag==0)return Result.Complete(data,flags)
            buffer=ByteArrayOutputStream(minOf(limit,maxOf(4096,data.remaining())))
            pts=ptsUs
        }
        val out=checkNotNull(buffer)
        if(pts!=ptsUs || data.remaining()>limit-out.size()){
            reset();return Result.Rejected
        }
        val part=ByteArray(data.remaining());data.get(part);out.write(part)
        combinedFlags=combinedFlags or flags
        if(flags and partialFlag!=0)return Result.Pending
        val result=Result.Complete(ByteBuffer.wrap(out.toByteArray()),combinedFlags and partialFlag.inv())
        reset();return result
    }
}
