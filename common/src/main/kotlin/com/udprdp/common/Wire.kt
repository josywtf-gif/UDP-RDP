package com.udprdp.common

import java.net.*
import java.nio.ByteBuffer
import org.json.JSONObject

object Wire {
    const val DISCOVERY = 50000
    const val VIDEO = 50001
    const val AUDIO = 50002
    const val CONTROL = 50003
    const val HELLO = "UDPRDP_HELLO_V1"
    const val MAGIC = 0x55445052
    const val HEADER = 16
    const val MTU = 1350
    const val PAYLOAD = MTU - HEADER
    const val KEY = 1
    const val CONFIG = 2
    const val END = 4
    fun socket(port: Int = 0): DatagramSocket = DatagramSocket(null).apply {
        reuseAddress = true
        bind(InetSocketAddress(port))
        soTimeout = 500
    }
    fun send(socket: DatagramSocket, host: InetAddress, port: Int, bytes: ByteArray) {
        socket.send(DatagramPacket(bytes, bytes.size, host, port))
    }
    fun control(type: String, session: String, extra: JSONObject = JSONObject()): ByteArray =
        extra.put("magic", HELLO).put("type", type).put("session", session).toString().toByteArray(Charsets.UTF_8)
    fun parse(bytes: ByteArray, length: Int): JSONObject? = runCatching {
        JSONObject(String(bytes, 0, length, Charsets.UTF_8)).takeIf { it.optString("magic") == HELLO }
    }.getOrNull()
    fun packets(id: Int, flags: Int, data: ByteArray): Sequence<ByteArray> = sequence {
        require(data.isNotEmpty())
        val count = (data.size + PAYLOAD - 1) / PAYLOAD
        require(count <= 8192)
        for (i in 0 until count) {
            val offset = i * PAYLOAD
            val n = minOf(PAYLOAD, data.size - offset)
            yield(ByteBuffer.allocate(HEADER + n).putInt(MAGIC).putInt(id)
                .putShort(i.toShort()).putShort(count.toShort())
                .put((flags or if (i == count - 1) END else 0).toByte())
                .put(0.toByte()).putShort(n.toShort()).put(data, offset, n).array())
        }
    }
    // Reuse a single UDP packet and backing array for all fragments of an access unit.
    fun sendVideoFrame(socket: DatagramSocket, host: InetAddress, id: Int, flags: Int, data: ByteArray) {
        require(data.isNotEmpty())
        val count=(data.size+PAYLOAD-1)/PAYLOAD
        require(count<=8192)
        val bytes=ByteArray(MTU)
        val b=ByteBuffer.wrap(bytes)
        val packet=DatagramPacket(bytes, bytes.size, host, VIDEO)
        for(i in 0 until count) {
            val offset=i*PAYLOAD
            val n=minOf(PAYLOAD,data.size-offset)
            b.clear()
            b.putInt(MAGIC).putInt(id).putShort(i.toShort()).putShort(count.toShort())
                .put((flags or if(i==count-1) END else 0).toByte()).put(0.toByte()).putShort(n.toShort())
                .put(data,offset,n)
            packet.length=HEADER+n
            socket.send(packet)
        }
    }
    data class Part(val id: Int, val index: Int, val count: Int, val flags: Int, val data: ByteArray)
    fun part(bytes: ByteArray, n: Int): Part? {
        if (n !in HEADER..MTU || n > bytes.size) return null
        val b = ByteBuffer.wrap(bytes, 0, n)
        if (b.int != MAGIC) return null
        val id = b.int
        val i = b.short.toInt() and 65535
        val count = b.short.toInt() and 65535
        val flags = b.get().toInt() and 255
        b.get()
        val size = b.short.toInt() and 65535
        if (count !in 1..8192 || i >= count || size != n - HEADER || size == 0) return null
        return Part(id,i,count,flags,ByteArray(size).also { b.get(it) })
    }
}
data class Frame(val id: Int, val flags: Int, val bytes: ByteArray)
class Assembler {
    private var id: Int? = null
    private var parts = arrayOfNulls<ByteArray>(0)
    private var received = 0
    private var flags = 0
    private var done = false
    var lost = false
        private set
    fun push(p: Wire.Part): Frame? {
        val old = id
        if (old != null && p.id - old < 0) return null
        if (old != p.id) {
            if (old != null && (!done || p.id - old > 1)) lost = true
            id = p.id; parts = arrayOfNulls(p.count); received = 0; flags = 0; done = false
        }
        if (done || p.count != parts.size) return null
        if (parts[p.index] == null) { parts[p.index] = p.data; received++; flags = flags or p.flags }
        if (received != parts.size) return null
        val out = ByteArray(parts.sumOf { it!!.size })
        var offset = 0
        parts.forEach { val bytes = it!!; bytes.copyInto(out, offset); offset += bytes.size }
        done = true
        return Frame(p.id, flags, out)
    }
    fun consumeLoss(): Boolean = lost.also { lost = false }
}
data class StreamSpec(val codec: String, val width: Int, val height: Int, val fps: Int, val audio: Boolean, val generation: Int) {
    fun json() = JSONObject().put("codec",codec).put("width",width).put("height",height).put("fps",fps).put("audio",audio).put("generation",generation)
    companion object {
        fun from(j: JSONObject): StreamSpec? = runCatching {
            StreamSpec(j.getString("codec"),j.getInt("width"),j.getInt("height"),j.getInt("fps"),j.getBoolean("audio"),j.getInt("generation"))
        }.getOrNull()?.takeIf { it.codec in listOf("video/avc","video/hevc") && it.width in 16..4096 && it.height in 16..4096 && it.fps in listOf(30,60,90,120) }
    }
}
