package com.udprdp.common

import java.net.InetAddress
import java.net.DatagramSocket
import android.os.ParcelFileDescriptor
import java.nio.ByteBuffer

/** Each handle belongs exclusively to its network worker. No JNI call can race close(). */
class NativeVideo private constructor(private var handle: Long) : AutoCloseable {
    private val metadata=LongArray(6)
    /** Extra assembly time charged to a single loss in the latest receivePooled call. */
    val tailWaitMs:Long get()=metadata[5]
    private val stats=LongArray(45)
    companion object {
        init { System.loadLibrary("udprdp_native") }
        @JvmStatic private external fun openNative(address: ByteArray, port: Int, token: Int, tcp: Boolean, receiver: Boolean, videoQos: Boolean, smooth: Boolean, local: ByteArray?, iface: String?, normalDeltaMbps:Int, largeDeltaMbps:Int, fps:Int, ltrExtended:Boolean): Long
        @JvmStatic private external fun pinNative(fd: Int, iface: String): Boolean
        @JvmStatic private external fun setDeltaPacingNative(handle:Long,normalMbps:Int,largeMbps:Int)
        fun pinInterface(socket: DatagramSocket, iface: String): Boolean = runCatching {
            ParcelFileDescriptor.fromDatagramSocket(socket).use { pinNative(it.fd,iface) }
        }.getOrDefault(false)
        @JvmStatic private external fun sendNative(handle: Long, id: Int, flags: Int, ptsUs: Long, encodeUs: Int, data: ByteArray, bitrate: Int, fec: Int, adaptiveSmooth: Boolean): Boolean
        @JvmStatic private external fun sendDirectNative(handle:Long,id:Int,flags:Int,ptsUs:Long,encodeUs:Int,data:ByteBuffer,size:Int,bitrate:Int,fec:Int,adaptiveSmooth:Boolean,budgetUs:Int,deltaWindowUntilNs:Long):Boolean
        @JvmStatic private external fun receiveNative(handle: Long, metadata: LongArray): ByteArray?
        @JvmStatic private external fun stageReceiveNative(handle:Long,metadata:LongArray):Int
        @JvmStatic private external fun copyReceiveNative(handle:Long,buffer:ByteBuffer?,size:Int):Boolean
        @JvmStatic private external fun statsNative(handle: Long, stats: LongArray, diagnostics:Boolean)
        @JvmStatic private external fun feedbackNative(handle:Long):Long
        @JvmStatic private external fun cancelNative(handle: Long)
        @JvmStatic private external fun closeNative(handle: Long)
        fun open(host: InetAddress, spec: StreamSpec, receiver: Boolean, videoQos: Boolean = false, route:LocalRoute?=null, normalDeltaMbps:Int=0, largeDeltaMbps:Int=0): NativeVideo {
            check(route==null || route.valid(host)) { "Сетевой интерфейс недоступен или конфликт маршрутов" }
            val h = openNative(host.address, Wire.VIDEO, spec.streamToken, spec.transport == "tcp", receiver, videoQos, spec.transport == "native_smooth",route?.local?.address,route?.takeIf { it.pinned }?.interfaceName,ManualTuning.deltaPacing(normalDeltaMbps),ManualTuning.deltaPacing(largeDeltaMbps),spec.fps,spec.ltr && spec.ltrExtended && spec.isNativeUdp)
            check(h != 0L) { "Не удалось открыть видеотранспорт " + spec.transport }
            return NativeVideo(h)
        }
    }
    /** Diagnostic stage change, on the same TX owner thread as sendDirect. */
    fun setDeltaPacing(normalMbps:Int,largeMbps:Int) = setDeltaPacingNative(handle,ManualTuning.deltaPacing(normalMbps),ManualTuning.deltaPacing(largeMbps))
    fun send(id:Int,flags:Int,ptsUs:Long,encodeUs:Int,data:ByteArray,bitrate:Int,fec:Int=3,adaptiveSmooth:Boolean=false):Boolean =
        sendNative(handle,id,flags,ptsUs,encodeUs,data,bitrate,fec,adaptiveSmooth)
    fun sendDirect(id:Int,flags:Int,ptsUs:Long,encodeUs:Int,data:ByteBuffer,size:Int,bitrate:Int,fec:Int,adaptiveSmooth:Boolean,budgetUs:Int=0,deltaWindowUntilNs:Long=0L):Boolean =
        sendDirectNative(handle,id,flags,ptsUs,encodeUs,data,size,bitrate,fec,adaptiveSmooth,budgetUs,deltaWindowUntilNs)
    fun receive(): Frame? {
        val payload=receiveNative(handle,metadata) ?: return null
        return Frame(metadata[0].toInt(),metadata[1].toInt(),payload,metadata[2],metadata[3].toInt())
    }
    /** Worker-owned staging; no Java byte array is allocated for native RX. */
    fun receivePooled(pool:VideoBufferPool):VideoAccessUnit? {
        metadata[5]=0L
        val size=stageReceiveNative(handle,metadata)
        if(size<=0)return null
        val lease=try {pool.tryAcquire(size)} catch(t:Throwable){copyReceiveNative(handle,null,0);throw t}
        if(lease==null){copyReceiveNative(handle,null,0);return null}
        if(!copyReceiveNative(handle,lease.buffer,size)){lease.close();return null}
        return VideoAccessUnit(metadata[0].toInt(),metadata[1].toInt(),metadata[2],metadata[3].toInt(),lease.buffer,lease,metadata[4].coerceIn(0L,2_000_000L))
    }
    /** Interval counters: lost frames, repaired shards, RX datagrams, invalid datagrams, partial expiry, missing IDs, reorder overflow, CRC failure, kernel socket drops (-1 if unavailable), actual RX buffer bytes, full UDP receive batches. */
    /** Borrowed worker-owned array: consume before the next call. */
    fun takeStats(diagnostics:Boolean=false):LongArray { statsNative(handle,stats,diagnostics);return stats }
    /** High 32 bits: losses; low 32 bits: repaired shards. Consumes both. */
    fun takeFeedback():Long=feedbackNative(handle)
    /** Only the network owner deletes the handle; cancellation can be concurrent. */
    @Synchronized fun cancel() { if(handle!=0L) cancelNative(handle) }
    @Synchronized override fun close() { if(handle!=0L) { closeNative(handle); handle=0L } }
}
