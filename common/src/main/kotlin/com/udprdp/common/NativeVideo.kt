package com.udprdp.common

import java.net.InetAddress
import java.nio.ByteBuffer

/** Each handle belongs exclusively to its network worker. No JNI call can race close(). */
class NativeVideo private constructor(private var handle: Long) : AutoCloseable {
    companion object {
        init { System.loadLibrary("udprdp_native") }
        @JvmStatic private external fun openNative(address: ByteArray, port: Int, token: Int, tcp: Boolean, receiver: Boolean, videoQos: Boolean, smooth: Boolean): Long
        @JvmStatic private external fun sendNative(handle: Long, id: Int, flags: Int, ptsUs: Long, encodeUs: Int, data: ByteArray, bitrate: Int, fec: Int, adaptiveSmooth: Boolean): Boolean
        @JvmStatic private external fun receiveNative(handle: Long): ByteArray?
        @JvmStatic private external fun statsNative(handle: Long): LongArray
        @JvmStatic private external fun closeNative(handle: Long)
        fun open(host: InetAddress, spec: StreamSpec, receiver: Boolean, videoQos: Boolean = false): NativeVideo {
            val h = openNative(host.address, Wire.VIDEO, spec.streamToken, spec.transport == "tcp", receiver, videoQos, spec.transport == "native_smooth")
            check(h != 0L) { "Не удалось открыть видеотранспорт " + spec.transport }
            return NativeVideo(h)
        }
    }
    fun send(id:Int,flags:Int,ptsUs:Long,encodeUs:Int,data:ByteArray,bitrate:Int,fec:Int=3,adaptiveSmooth:Boolean=false):Boolean =
        sendNative(handle,id,flags,ptsUs,encodeUs,data,bitrate,fec,adaptiveSmooth)
    fun receive(): Frame? {
        val raw = receiveNative(handle) ?: return null
        val b=ByteBuffer.wrap(raw)
        val id=b.int; val flags=b.int; val pts=b.long; val enc=b.int
        return Frame(id,flags,ByteArray(b.remaining()).also { b.get(it) },pts,enc)
    }
    /** Interval counters: lost frames, repaired shards, RX datagrams, invalid datagrams, partial expiry, missing IDs, reorder overflow, CRC failure, kernel socket drops (-1 if unavailable), actual RX buffer bytes, full UDP receive batches. */
    fun takeStats():LongArray = statsNative(handle)
    override fun close() { if(handle!=0L) { closeNative(handle); handle=0L } }
}
