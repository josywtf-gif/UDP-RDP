package com.udprdp.common

import java.net.InetAddress
import java.nio.ByteBuffer

/** Each handle belongs exclusively to its network worker. No JNI call can race close(). */
class NativeVideo private constructor(private var handle: Long) : AutoCloseable {
    private val metadata=LongArray(5)
    private val stats=LongArray(40)
    companion object {
        init { System.loadLibrary("udprdp_native") }
        @JvmStatic private external fun openNative(address: ByteArray, port: Int, token: Int, tcp: Boolean, receiver: Boolean, videoQos: Boolean, smooth: Boolean): Long
        @JvmStatic private external fun sendNative(handle: Long, id: Int, flags: Int, ptsUs: Long, encodeUs: Int, data: ByteArray, bitrate: Int, fec: Int, adaptiveSmooth: Boolean): Boolean
        @JvmStatic private external fun sendDirectNative(handle:Long,id:Int,flags:Int,ptsUs:Long,encodeUs:Int,data:ByteBuffer,size:Int,bitrate:Int,fec:Int,adaptiveSmooth:Boolean):Boolean
        @JvmStatic private external fun allocatePreparedNative():Long
        @JvmStatic private external fun prepareDirectNative(handle:Long,data:ByteBuffer,size:Int,flags:Int,fec:Int):Boolean
        @JvmStatic private external fun sendPreparedDirectNative(handle:Long,prepared:Long,id:Int,flags:Int,ptsUs:Long,encodeUs:Int,data:ByteBuffer,size:Int,bitrate:Int,fec:Int,adaptiveSmooth:Boolean):Boolean
        @JvmStatic private external fun closePreparedNative(handle:Long)
        fun allocatePreparation():Preparation?=allocatePreparedNative().takeIf{it!=0L}?.let{Preparation(it)}
        @JvmStatic private external fun receiveNative(handle: Long, metadata: LongArray): ByteArray?
        @JvmStatic private external fun stageReceiveNative(handle:Long,metadata:LongArray):Int
        @JvmStatic private external fun copyReceiveNative(handle:Long,buffer:ByteBuffer?,size:Int):Boolean
        @JvmStatic private external fun statsNative(handle: Long, stats: LongArray)
        @JvmStatic private external fun feedbackNative(handle:Long):Long
        @JvmStatic private external fun cancelNative(handle: Long)
        @JvmStatic private external fun closeNative(handle: Long)
        fun open(host: InetAddress, spec: StreamSpec, receiver: Boolean, videoQos: Boolean = false): NativeVideo {
            val h = openNative(host.address, Wire.VIDEO, spec.streamToken, spec.transport == "tcp", receiver, videoQos, spec.transport == "native_smooth")
            check(h != 0L) { "Не удалось открыть видеотранспорт " + spec.transport }
            return NativeVideo(h)
        }
    }
    fun send(id:Int,flags:Int,ptsUs:Long,encodeUs:Int,data:ByteArray,bitrate:Int,fec:Int=3,adaptiveSmooth:Boolean=false):Boolean =
        sendNative(handle,id,flags,ptsUs,encodeUs,data,bitrate,fec,adaptiveSmooth)
    /** Slot ownership is transferred from preparation to network; never concurrent. */
    class Preparation internal constructor(internal val nativeHandle:Long):AutoCloseable {
        private val closed=java.util.concurrent.atomic.AtomicBoolean()
        fun prepare(data:ByteBuffer,size:Int,flags:Int,fec:Int):Boolean =
            !closed.get() && prepareDirectNative(nativeHandle,data,size,flags,fec)
        override fun close(){if(closed.compareAndSet(false,true))closePreparedNative(nativeHandle)}
    }
    fun sendDirect(id:Int,flags:Int,ptsUs:Long,encodeUs:Int,data:ByteBuffer,size:Int,bitrate:Int,fec:Int,adaptiveSmooth:Boolean,prepared:Preparation?=null):Boolean =
        if(prepared==null)sendDirectNative(handle,id,flags,ptsUs,encodeUs,data,size,bitrate,fec,adaptiveSmooth)
        else sendPreparedDirectNative(handle,prepared.nativeHandle,id,flags,ptsUs,encodeUs,data,size,bitrate,fec,adaptiveSmooth)
    fun receive(): Frame? {
        val payload=receiveNative(handle,metadata) ?: return null
        return Frame(metadata[0].toInt(),metadata[1].toInt(),payload,metadata[2],metadata[3].toInt())
    }
    /** Worker-owned staging; no Java byte array is allocated for native RX. */
    fun receivePooled(pool:VideoBufferPool):VideoAccessUnit? {
        val size=stageReceiveNative(handle,metadata)
        if(size<=0)return null
        val lease=try {pool.tryAcquire(size)} catch(t:Throwable){copyReceiveNative(handle,null,0);throw t}
        if(lease==null){copyReceiveNative(handle,null,0);return null}
        if(!copyReceiveNative(handle,lease.buffer,size)){lease.close();return null}
        return VideoAccessUnit(metadata[0].toInt(),metadata[1].toInt(),metadata[2],metadata[3].toInt(),lease.buffer,lease,metadata[4].coerceIn(0L,2_000_000L))
    }
    /** Interval counters: lost frames, repaired shards, RX datagrams, invalid datagrams, partial expiry, missing IDs, reorder overflow, CRC failure, kernel socket drops (-1 if unavailable), actual RX buffer bytes, full UDP receive batches. */
    /** Borrowed worker-owned array: consume before the next call. */
    fun takeStats():LongArray { statsNative(handle,stats);return stats }
    /** High 32 bits: losses; low 32 bits: repaired shards. Consumes both. */
    fun takeFeedback():Long=feedbackNative(handle)
    /** Only the network owner deletes the handle; cancellation can be concurrent. */
    @Synchronized fun cancel() { if(handle!=0L) cancelNative(handle) }
    @Synchronized override fun close() { if(handle!=0L) { closeNative(handle); handle=0L } }
}
