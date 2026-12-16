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
    const val VERSION = 6
    const val PAYLOAD = MTU - HEADER - 2 // space for parity length
    const val FEC = 8
    const val KEY = 1
    const val CONFIG = 2
    const val END = 4
    const val DISCONTINUITY = 16 // independent reference-chain start
    // Native UDP only, negotiated ltrExtended: bit 3 plus bits 5..7 encode 2..9
    // deliberately untransmitted AUs immediately preceding this complete P AU.
    // Legacy Wire.FEC uses bit 3 only in the distinct legacy packet format.
    private const val LOCAL_SERIES_MASK=0xe8
    fun localSeriesFlags(count:Int):Int {
        require(count in 2..9)
        return 8 or ((count-2) shl 5)
    }
    fun localSeriesCount(flags:Int):Int {
        val raw=flags and END.inv()
        return if(raw and 8!=0 && raw and LOCAL_SERIES_MASK.inv()==0) 2+(raw ushr 5) else 0
    }
    fun socket(port: Int = 0, route: LocalRoute? = null, peer: InetAddress? = null,
               bindLocal:InetAddress?=null): DatagramSocket {
        require(route==null || bindLocal==null) { "A socket must have exactly one explicit route" }
        val socket=DatagramSocket(null)
        try {
            socket.reuseAddress=true
            route?.prepare(socket,peer)
            val local=route?.local ?: bindLocal
            socket.bind(if(local==null)InetSocketAddress(port) else InetSocketAddress(local,port))
            socket.soTimeout=500
            return socket
        } catch(t:Throwable) { socket.close();throw t }
    }
    fun send(socket: DatagramSocket, host: InetAddress, port: Int, bytes: ByteArray) {
        socket.send(DatagramPacket(bytes, bytes.size, host, port))
    }
    fun control(type: String, session: String, extra: JSONObject = JSONObject()): ByteArray =
        extra.put("magic", HELLO).put("type", type).put("session", session).toString().toByteArray(Charsets.UTF_8)
    fun parse(bytes: ByteArray, length: Int): JSONObject? = runCatching {
        JSONObject(String(bytes, 0, length, Charsets.UTF_8)).takeIf { it.optString("magic") == HELLO }
    }.getOrNull()
    private fun groupSize(flags: Int) = if (flags and KEY != 0) 4 else 8

    // One XOR repair shard per group; no retransmission or RTT dependency.
    private inline fun emit(id: Int, flags: Int, data: ByteArray, fec: Boolean,
                            send: (ByteArray, Int) -> Unit) {
        require(data.isNotEmpty())
        val count = (data.size + PAYLOAD - 1) / PAYLOAD
        require(count <= 8192)
        val bytes = ByteArray(MTU)
        val b = ByteBuffer.wrap(bytes)
        val group = groupSize(flags)
        // Interleave four independent XOR groups. A short Wi-Fi burst now
        // damages different groups instead of destroying one repair group.
        val depth = if (fec) 4 else 1
        for (window in 0 until count step (group * depth)) {
            val groups = minOf(depth, (count - window + group - 1) / group)
            val parity = if (fec) Array(groups) { ByteArray(PAYLOAD) } else emptyArray()
            for (slot in 0 until group) {
                for (lane in 0 until groups) {
                    val i = window + lane * group + slot
                    if (i >= count) continue
                    val offset = i * PAYLOAD
                    val n = minOf(PAYLOAD, data.size - offset)
                    b.clear()
                    b.putInt(MAGIC).putInt(id).putShort(i.toShort()).putShort(count.toShort())
                        .put((flags or if (i == count - 1) END else 0).toByte())
                        .put(VERSION.toByte()).putShort(n.toShort()).put(data, offset, n)
                    send(bytes, HEADER + n)
                    if (fec) {
                        val repair = parity[lane]
                        for (j in 0 until n) repair[j] = (repair[j].toInt() xor data[offset+j].toInt()).toByte()
                    }
                }
            }
            if (fec) for (lane in 0 until groups) {
                val first = window + lane * group
                val last = minOf(count, first + group) - 1
                val lastSize = minOf(PAYLOAD, data.size - last * PAYLOAD)
                b.clear()
                b.putInt(MAGIC).putInt(id).putShort(first.toShort()).putShort(count.toShort())
                    .put((flags or FEC).toByte()).put(VERSION.toByte())
                    .putShort((PAYLOAD + 2).toShort()).putShort(lastSize.toShort()).put(parity[lane])
                send(bytes, MTU)
            }
        }
    }

    fun packets(id: Int, flags: Int, data: ByteArray, fec: Boolean = false): Sequence<ByteArray> {
        val result = ArrayList<ByteArray>()
        emit(id, flags, data, fec) { bytes, n -> result.add(bytes.copyOf(n)) }
        return result.asSequence()
    }

    fun sendVideoFrame(socket: DatagramSocket, host: InetAddress, id: Int, flags: Int,
                       data: ByteArray, bitrate: Int = 8_000_000, keepSending: () -> Boolean = { true }) {
        val packet = DatagramPacket(ByteArray(0), 0, host, VIDEO)
        // Pace packet bursts against one monotonic deadline. Do not accumulate
        // Android scheduler oversleep at every burst, or large IDRs monopolize the sender.
        val rate = (bitrate.toLong() * 6).coerceIn(80_000_000L, 180_000_000L)
        var burstBytes = 0L
        var burstPackets = 0
        var deadline = System.nanoTime()
        emit(id, flags, data, true) { bytes, n ->
            if (!keepSending() || Thread.currentThread().isInterrupted) return
            if (burstPackets == 6) {
                // Limit catch-up to 1 ms after a scheduler stall: never dump an entire frame at once.
                deadline = maxOf(deadline, System.nanoTime() - 1_000_000L) +
                    burstBytes * 8_000_000_000L / rate
                var wait = deadline - System.nanoTime()
                while (wait > 0 && keepSending() && !Thread.currentThread().isInterrupted) {
                    java.util.concurrent.locks.LockSupport.parkNanos(wait)
                    wait = deadline - System.nanoTime()
                }
                if (!keepSending() || Thread.currentThread().isInterrupted) return
                burstBytes = 0
                burstPackets = 0
            }
            packet.setData(bytes, 0, n)
            socket.send(packet)
            burstBytes += n
            burstPackets++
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
        if (b.get().toInt() != VERSION) return null
        val size = b.short.toInt() and 65535
        if (count !in 1..8192 || i >= count || size != n - HEADER || size == 0 ||
            flags and (KEY or CONFIG or END or FEC or DISCONTINUITY).inv() != 0) return null
        if (flags and FEC != 0) {
            if (size != PAYLOAD+2 || i % groupSize(flags) != 0 || flags and END != 0) return null
        } else if (size > PAYLOAD || (i != count-1 && size != PAYLOAD) ||
            ((flags and END != 0) != (i == count-1))) return null
        return Part(id,i,count,flags,ByteArray(size).also { b.get(it) })
    }

    // Configuration and IDR are one atomic access unit on the wire.
    fun keyUnit(config: ByteArray, frame: ByteArray): ByteArray =
        ByteBuffer.allocate(4+config.size+frame.size).putInt(config.size).put(config).put(frame).array()

    fun splitKeyUnit(bytes: ByteArray): Pair<ByteArray, ByteArray>? {
        if (bytes.size < 5) return null
        val n = ByteBuffer.wrap(bytes).int
        if (n < 0 || n >= bytes.size-4) return null
        return bytes.copyOfRange(4,4+n) to bytes.copyOfRange(4+n,bytes.size)
    }

    internal fun fecGroup(flags: Int) = groupSize(flags)
}
data class Frame(val id: Int, val flags: Int, val bytes: ByteArray, val ptsUs: Long = -1L, val encodeUs: Int = -1)

class Assembler(private val reorderNs: Long = 6_000_000L) {
    private class Pending(val count: Int, val flags: Int) {
        val parts = arrayOfNulls<ByteArray>(count)
        val parity = HashMap<Int, ByteArray>()
        var received = 0
        fun add(p: Wire.Part): Int {
            if (p.count != count || p.flags and (Wire.KEY or Wire.CONFIG or Wire.DISCONTINUITY) != flags) return 0
            val group = Wire.fecGroup(flags)
            val first = p.index / group * group
            if (p.flags and Wire.FEC != 0) parity[first] = p.data
            else if (parts[p.index] == null) { parts[p.index] = p.data; received++ }
            val repair = parity[first] ?: return 0
            val limit = minOf(count, first+group)
            var missing = -1
            for (i in first until limit) if (parts[i] == null) {
                if (missing >= 0) return 0
                missing = i
            }
            if (missing < 0) { parity.remove(first); return 0 }
            val lastSize = ByteBuffer.wrap(repair).short.toInt() and 65535
            if (lastSize !in 1..Wire.PAYLOAD || (limit != count && lastSize != Wire.PAYLOAD)) return 0
            val m = missing
            val size = if (m == limit-1) lastSize else Wire.PAYLOAD
            val data = repair.copyOfRange(2,2+size)
            for (i in first until limit) if (i != m) {
                val known = parts[i]!!
                for (j in 0 until minOf(size,known.size)) data[j] = (data[j].toInt() xor known[j].toInt()).toByte()
            }
            parts[m] = data
            received++
            parity.remove(first)
            return 1
        }
        fun complete() = received == count
        fun frame(id: Int): Frame {
            val out = ByteArray(parts.sumOf { it!!.size })
            var offset = 0
            for (p in parts) { val bytes = p!!; bytes.copyInto(out,offset); offset += bytes.size }
            return Frame(id,flags or Wire.END,out)
        }
    }
    private val pending = HashMap<Int, Pending>()
    private var expected: Int? = null
    private var gapSince: Long? = null
    var lost = false
        private set
    var repaired = 0
        private set

    fun push(p: Wire.Part, nowNs: Long = System.nanoTime()): Frame? {
        val next = expected ?: p.id.also { expected = it }
        if (p.id-next < 0) return poll(nowNs)
        // A very large jump cannot retain a huge window of stale frames.
        if (p.id-next >= 3) {
            pending.clear(); expected=p.id; gapSince=null; lost=true
        }
        val state = pending.getOrPut(p.id) { Pending(p.count,p.flags and (Wire.KEY or Wire.CONFIG or Wire.DISCONTINUITY)) }
        repaired += state.add(p)
        return poll(nowNs)
    }
    fun poll(nowNs: Long = System.nanoTime()): Frame? {
        val next = expected ?: return null
        val state = pending[next]
        if (state?.complete() == true) {
            pending.remove(next); expected=next+1; gapSince=null
            return state.frame(next)
        }
        // A complete random-access picture can recover immediately; waiting for
        // an older incomplete reference frame would only add latency.
        val recovery = pending.entries
            .filter { it.key-next > 0 && it.value.flags and Wire.KEY != 0 && it.value.complete() }
            .minByOrNull { it.key-next }
        if (recovery != null) {
            val id = recovery.key
            val frame = recovery.value.frame(id)
            pending.keys.removeAll { it-next >= 0 && it-id <= 0 }
            expected = id+1; gapSince = null; lost = true
            return frame
        }
        val newer = pending.keys.filter { it-next > 0 }.minByOrNull { it-next }
        if (newer == null) { gapSince=null; return null }
        val since = gapSince ?: nowNs.also { gapSince=it }
        if (nowNs-since < reorderNs && pending.size < 3) return null
        pending.remove(next); expected=newer; gapSince=null; lost=true
        return poll(nowNs)
    }
    fun consumeLoss(): Boolean = lost.also { lost=false }
}
/** Bounded startup-only trace deduplication, shared by control and UI threads. */
class StartTrace {
    private var key:Pair<String,Int>?=null
    private val seen=mutableSetOf<String>()
    @Synchronized fun first(session:String,generation:Int,stage:String):Boolean {
        if(session.isBlank() || generation<=0)return false
        val next=session to generation
        if(key!=next){key=next;seen.clear()}
        return seen.size<12 && seen.add(stage)
    }
}
data class StreamSpec(val codec: String, val width: Int, val height: Int, val fps: Int, val audio: Boolean, val generation: Int, val transport: String = "native", val streamToken: Int = 0, val ltr:Boolean=false, val ltrExtended:Boolean=false) {
    val isNativeUdp: Boolean get() = transport == "native" || transport == "native_smooth"
    fun json() = JSONObject().put("wire",Wire.VERSION).put("codec",codec).put("width",width).put("height",height).put("fps",fps).put("audio",audio).put("generation",generation).put("transport",transport).put("streamToken",streamToken).apply { if(ltr){put("ltr",1);if(ltrExtended)put("ltrExtended",1)} }
    companion object {
        fun from(j: JSONObject): StreamSpec? = runCatching {
            require(j.getInt("wire")==Wire.VERSION)
            val extended=j.optInt("ltrExtended",0)==1
            val ltr=j.optInt("ltr",0)==1 && j.optString("codec")=="video/avc" &&
                LtrRecovery.peerProfile(extended,j.getInt("width"),j.getInt("height"),j.getInt("fps")) &&
                j.optString("transport") in listOf("native","native_smooth","tcp")
            StreamSpec(j.getString("codec"),j.getInt("width"),j.getInt("height"),j.getInt("fps"),j.getBoolean("audio"),j.getInt("generation"),j.getString("transport"),j.getInt("streamToken"),ltr,ltr && extended).also { require(it.transport in listOf("native","tcp","legacy","native_smooth")) }
        }.getOrNull()?.takeIf { it.codec in listOf("video/avc","video/hevc") && it.width in 16..4096 && it.height in 16..4096 && it.fps in StreamQualityPreset.streamFps }
    }
}

/** Receiver preferences are session-scoped, supplied by the sender on START.
 * Optional fields keep Wire v4 compatible with previously released peers. */
data class ReceiverOptions(
    val low: Boolean = true,
    val surface: Boolean = true,
    val balanced: Boolean = false,
    val wifiHigh: Boolean = false,
    val mute: Boolean = false,
    val overlay: Boolean = true,
    val pacerWaitMs: Int = FramePacer.AUTO_WAIT_MS,
    val phaseMode: Int = ManualTuning.AUTO,
    val audioTargetMs: Int = ManualTuning.AUTO
) {
    fun json() = JSONObject().put("low",low).put("surface",surface)
        .put("balanced",balanced).put("wifiHigh",wifiHigh).put("mute",mute).put("overlay",overlay)
        .apply {
            if(FramePacer.normalizeWaitMs(pacerWaitMs)!=FramePacer.AUTO_WAIT_MS)put("pacerWaitMs",pacerWaitMs)
            if(ManualTuning.switchMode(phaseMode)==ManualTuning.OFF)put("phaseMode",phaseMode)
            if(ManualTuning.audioTarget(audioTargetMs)!=0)put("audioTargetMs",audioTargetMs)
        }
    companion object {
        fun from(j: JSONObject?) = ReceiverOptions(
            j?.optBoolean("low",true) ?: true, j?.optBoolean("surface",true) ?: true,
            j?.optBoolean("balanced",false) ?: false, j?.optBoolean("wifiHigh",false) ?: false,
            j?.optBoolean("mute",false) ?: false, j?.optBoolean("overlay",true) ?: true,
            FramePacer.normalizeWaitMs(j?.optInt("pacerWaitMs",FramePacer.AUTO_WAIT_MS) ?: FramePacer.AUTO_WAIT_MS),
            ManualTuning.switchMode(j?.optInt("phaseMode",0) ?: 0),ManualTuning.audioTarget(j?.optInt("audioTargetMs",0) ?: 0)
        )
    }
}
