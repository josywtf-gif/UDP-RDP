package com.udprdp.calibration

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import com.udprdp.common.*
import org.json.JSONObject
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Control thread owns requests. The temporary RX worker exclusively owns JNI. */
class CalibrationResponder(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private data class Owner(val peer: InetSocketAddress, val session: String, val nonce: String)
    private class Stage {
        private val seen = BooleanArray(CalibrationProtocol.FRAMES)
        private val transit = LongArray(CalibrationProtocol.FRAMES)
        private var count = 0
        private var keys = 0
        private var receivedBytes = 0L
        @Synchronized fun add(index: Int, frame: Frame, nowUs: Long) {
            if (seen[index]) return
            seen[index] = true
            transit[count++] = nowUs - frame.ptsUs
            receivedBytes += frame.bytes.size
            if (frame.flags and Wire.KEY != 0) keys++
        }
        @Synchronized fun report(): JSONObject {
            val ordered = transit.copyOf(count).sortedArray()
            val jitter = if (count > 0) ordered[(count * 95 + 99) / 100 - 1] - ordered[0] else -1
            return JSONObject().put("received", count).put("keys", keys).put("jitterUs", jitter).put("receivedBytes", receivedBytes)
        }
    }
    private class Job(val owner: Owner, val token: Int, val transport: String) {
        val stop = AtomicBoolean(false)
        val stages = Array(CalibrationProtocol.MAX_STAGES) { Stage() }
        @Volatile var ready = false
        @Volatile var done = false
        @Volatile var error = ""
        @Volatile var repairs = 0L
        @Volatile var holes = 0L
        var worker: Thread? = null
    }
    private var job: Job? = null
    private var lastClosed: Owner? = null
    @Synchronized fun isBusy(): Boolean = job?.done == false
    @Synchronized fun handle(socket: DatagramSocket, from: InetSocketAddress, j: JSONObject) {
        if (!CalibrationProtocol.valid(j)) return
        val type = j.optString("type")
        val owner = Owner(from, j.optString("session"), j.optString("nonce"))
        fun reply(extra: JSONObject) {
            extra.put("wire", Wire.VERSION).put("calSchema", CalibrationProtocol.SCHEMA)
                .put("nonce", owner.nonce).put("seq", j.optInt("seq"))
            runCatching { Wire.send(socket, from.address, from.port, Wire.control(type + "Ack", owner.session, extra)) }
        }
        if (type == CalibrationProtocol.OPEN) {
            if (job?.done == true && job?.owner != owner) job = null
            if (job == null) {
                val transport = j.optString("transport")
                if (transport !in listOf("native", "native_smooth", "tcp") || !j.has("token")) return
                val next = Job(owner, j.optInt("token"), transport)
                job = next
                next.worker = thread(name = "preflight-rx") {
                    var lock: WifiManager.WifiLock? = null
                    try {
                        @Suppress("DEPRECATION")
                        val mode = if (Build.VERSION.SDK_INT < 34 && j.optBoolean("wifiHigh"))
                            WifiManager.WIFI_MODE_FULL_HIGH_PERF else WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                        runCatching {
                            lock = app.getSystemService(WifiManager::class.java).createWifiLock(mode, "UDP-RDP:preflight")
                                .apply { setReferenceCounted(false); acquire() }
                        }
                        val spec = StreamSpec("video/avc", 640, 360, 60, false, 0, transport, next.token)
                        NativeVideo.open(from.address, spec, true).use { native ->
                            next.ready = true
                            val deadline = SystemClock.elapsedRealtime() + CalibrationProtocol.MAX_MS
                            var statsAt = 0L
                            while (!next.stop.get() && SystemClock.elapsedRealtime() < deadline) {
                                val frame = native.receive()
                                if (frame != null && frame.id in 1..CalibrationProtocol.FRAMES * CalibrationProtocol.MAX_STAGES) {
                                    val index = frame.id - 1
                                    next.stages[index / CalibrationProtocol.FRAMES].add(index % CalibrationProtocol.FRAMES, frame, System.nanoTime()/1000)
                                }
                                val now = SystemClock.elapsedRealtime()
                                if (now - statsAt >= 100) {
                                    val stats = native.takeStats()
                                    next.repairs += stats[1]
                                    next.holes += stats[14]
                                    statsAt = now
                                }
                            }
                        }
                    } catch (e: Throwable) {
                        next.error = (e.message ?: e.javaClass.simpleName).take(160)
                    } finally {
                        runCatching { lock?.release() }
                        next.done = true
                    }
                }
            }
            val current = job ?: return
            if (current.owner != owner || current.token != j.optInt("token") || current.transport != j.optString("transport")) return
            reply(JSONObject().put("status", if (current.done) "error" else if (current.ready) "ok" else "pending")
                .put("error", current.error))
            return
        }
        val current = job
        if (type == CalibrationProtocol.CLOSE && (current == null || current.owner != owner)) {
            if (lastClosed == owner) reply(JSONObject().put("status", "ok"))
            return
        }
        if (current == null || current.owner != owner) return
        when (type) {
            CalibrationProtocol.PING -> if (current.ready && !current.done) reply(JSONObject().put("status", "ok"))
            CalibrationProtocol.REPORT -> {
                val stage = j.optInt("stage", -1)
                if (current.ready && !current.done && stage in current.stages.indices)
                    reply(current.stages[stage].report().put("status", "ok").put("repairsTotal", current.repairs).put("holesTotal", current.holes))
            }
            CalibrationProtocol.CLOSE -> {
                current.stop.set(true)
                if (current.done) {
                    lastClosed = owner
                    job = null
                    reply(JSONObject().put("status", "ok"))
                } else reply(JSONObject().put("status", "pending"))
            }
        }
    }
    @Synchronized override fun close() {
        job?.stop?.set(true)
        job?.worker?.join(200)
        if (job?.done == true) job = null
        lastClosed = null
    }
}
