package com.udprdp.calibration

import android.os.SystemClock
import com.udprdp.common.*
import org.json.JSONObject
import java.net.*
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.ceil

/** Runs only before the encoder is created. Uses the real video port, native
 * packet pacing, TCP framing and RS-FEC with synthetic access units. */
class CalibrationController(
    private val host: InetAddress, private val session: String, private val transport: String,
    private val videoQos: Boolean, private val wifiHigh: Boolean,
    private val active: () -> Boolean, private val progress: (String) -> Unit,
    private val log: (String) -> Unit
) {
    private val nonce = UUID.randomUUID().toString()
    private val token = ThreadLocalRandom.current().nextInt()
    private var seq = 0
    private fun checkActive() = check(active()) { "Проверка сети отменена" }
    private fun exchange(socket: DatagramSocket, type: String, timeoutMs: Long,
                         extra: JSONObject = JSONObject(), cleanup: Boolean = false): JSONObject? {
        val id = ++seq
        extra.put("wire", Wire.VERSION).put("calSchema", CalibrationProtocol.SCHEMA)
            .put("nonce", nonce).put("seq", id)
        val bytes = Wire.control(type, session, extra)
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        val buffer = ByteArray(2048)
        var lastSend = Long.MIN_VALUE
        while ((cleanup || active()) && SystemClock.elapsedRealtime() < deadline) {
            val now = SystemClock.elapsedRealtime()
            if (lastSend == Long.MIN_VALUE || now - lastSend >= 80) {
                Wire.send(socket, host, Wire.CONTROL, bytes)
                lastSend = now
            }
            socket.soTimeout = minOf(40L, (deadline-now).coerceAtLeast(1)).toInt()
            val packet = DatagramPacket(buffer, buffer.size)
            try { socket.receive(packet) } catch (_: SocketTimeoutException) { continue }
            if (packet.address != host || packet.port != Wire.CONTROL) continue
            val reply = Wire.parse(buffer, packet.length) ?: continue
            if (!CalibrationProtocol.valid(reply) || reply.optString("session") != session ||
                reply.optString("nonce") != nonce || reply.optInt("seq") != id ||
                reply.optString("type") != type + "Ack") continue
            when (reply.optString("status")) {
                "ok" -> return reply
                "error" -> error("Проверка приёмника: " + reply.optString("error"))
            }
        }
        return null
    }
    private fun percentile(values: List<Long>): Long {
        if (values.isEmpty()) return -1
        val sorted = values.sorted()
        return sorted[(sorted.size * 95 + 99) / 100 - 1]
    }
    private fun ping(socket: DatagramSocket): Long? {
        val start = System.nanoTime()
        return exchange(socket, CalibrationProtocol.PING, 75)?.let { (System.nanoTime() - start)/1000 }
    }
    private fun sleepUntil(target: Long) {
        while (active()) {
            val remain = target - System.nanoTime()
            if (remain <= 0) return
            Thread.sleep((remain/1_000_000).coerceAtLeast(1))
        }
        checkActive()
    }
    fun run(ceiling: Int): CalibrationResult {
        require(transport in listOf("native", "native_smooth", "tcp"))
        Wire.socket().use { socket ->
            var completed = false
            try {
                progress("Проверка связи с приёмником…")
                val open = JSONObject().put("token", token).put("transport", transport).put("wifiHigh", wifiHigh)
                check(exchange(socket, CalibrationProtocol.OPEN, 1500, open) != null) {
                    "Приёмник не поддерживает предварительную проверку или недоступен. Обновите оба приложения."
                }
                checkActive()
                val baseline = ArrayList<Long>()
                repeat(5) { ping(socket)?.let(baseline::add); Thread.sleep(35) }
                check(baseline.size >= 3) { "Нестабильный управляющий канал" }
                val base = percentile(baseline)
                val limit = ceil((ceiling + 2_000_000) / 750_000.0).toInt().coerceIn(5, 72)
                val rates = (listOf(4, 8, 12, 18, 26, 38, 54, 72).filter { it < limit } + limit).distinct()
                val results = ArrayList<StageResult>()
                val spec = StreamSpec("video/avc", 640, 360, 60, false, 0, transport, token)
                NativeVideo.open(host, spec, false, videoQos).use { native ->
                    // Open/prime TCP and initialise the receiver sequence without
                    // counting the warm-up access unit in the measurement.
                    var primed = false
                    for (attempt in 0..2) {
                        checkActive()
                        if (native.send(0, Wire.KEY, System.nanoTime()/1000, 0, ByteArray(4096), 4_000_000, 3)) { primed = true; break }
                        Thread.sleep(40)
                    }
                    check(primed) { "Не удалось открыть тестовый видеоканал" }
                    Thread.sleep(100)
                    for ((stage, mbps) in rates.withIndex()) {
                        checkActive()
                        val rate = mbps * 1_000_000
                        progress("Проверка сети: " + mbps + " Мбит/с (" + (stage+1) + "/" + rates.size + ")")
                        val samples = ArrayList<Long>()
                        var pingAttempts = 0
                        val probing = AtomicBoolean(true)
                        val pinger = thread(name = "preflight-rtt") {
                            while (probing.get() && active()) {
                                pingAttempts++
                                runCatching { ping(socket) }.getOrNull()?.let(samples::add)
                                if (probing.get()) Thread.sleep(60)
                            }
                        }
                        val sendTimes = ArrayList<Long>()
                        var failed = 0
                        var late = 0
                        // Two 3x IDR-like bursts, constant mean payload over 36 frames.
                        val size = (rate.toLong() * CalibrationProtocol.FRAMES / 8 / 60 /
                            (CalibrationProtocol.FRAMES + 4)).toInt().coerceAtLeast(1)
                        val regular = ByteArray(size)
                        val key = ByteArray(size * 3)
                        val start = System.nanoTime()
                        try {
                            repeat(CalibrationProtocol.FRAMES) { index ->
                                checkActive()
                                val due = start + index * 1_000_000_000L / 60
                                sleepUntil(due)
                                val before = System.nanoTime()
                                if (before - due > 16_666_667L) late++
                                val isKey = index == 0 || index == CalibrationProtocol.FRAMES / 2
                                val ok = native.send(stage * CalibrationProtocol.FRAMES + index + 1,
                                    if (isKey) Wire.KEY else 0, due/1000, 0,
                                    if (isKey) key else regular, rate, 3, transport == "native" && index >= CalibrationProtocol.FRAMES / 2)
                                sendTimes.add((System.nanoTime()-before)/1000)
                                if (!ok) failed++
                            }
                        } finally {
                            probing.set(false)
                            pinger.join(250)
                        }
                        check(!pinger.isAlive) { "Проверка RTT не завершилась" }
                        Thread.sleep(180)
                        val response = exchange(socket, CalibrationProtocol.REPORT, 450,
                            JSONObject().put("stage", stage)) ?: error("Нет отчёта о проверке сети")
                        val result = StageResult(rate, response.optInt("received"), response.optInt("keys"),
                            response.optLong("jitterUs", -1), percentile(samples), percentile(sendTimes),
                            failed, late, samples.size, response.optLong("receivedBytes", 0), pingAttempts)
                        results.add(result)
                        log("Preflight stage=" + result + "; stable=" + result.stable(base) +
                            "; repairsTotal=" + response.optLong("repairsTotal") + "; holesTotal=" + response.optLong("holesTotal"))
                        if (!result.stable(base)) break
                    }
                }
                val result = CalibrationResult(base, results.toList())
                log("Preflight baselineP95Us=" + base + "; stablePayload=" + result.stablePayloadRate + "; budget=" + result.videoBudget)
                check(result.videoBudget > 0) { "Не найден стабильный профиль сети" }
                completed = true
                return result
            } finally {
                // Receiver ACK is sent only AFTER its native socket is closed.
                val closed = runCatching { exchange(socket, CalibrationProtocol.CLOSE, 1000, cleanup = true) }.getOrNull()
                if (completed && active() && closed == null) error("Приёмник не завершил проверку сети")
            }
        }
    }
}
