package com.udprdp.sender

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import com.udprdp.common.SessionMetrics
import com.udprdp.common.StreamSpec
import com.udprdp.common.SourceAgeWindow
import org.json.JSONObject
import java.io.BufferedWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes an incremental UTF-8 session report into MediaStore Downloads.
 * Only the sender's control worker appends; synchronized finish also handles
 * local stop, remote stop, projection revocation and connection errors.
 */
internal class SessionReport private constructor(
    private val context: Context,
    private val uri: Uri,
    val name: String,
    private val writer: BufferedWriter
) {
    companion object {
        private fun fmt(value: Double?): String = if(value == null || !value.isFinite()) "—"
            else String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')

        fun open(context: Context, options: Intent): SessionReport {
            val app = context.applicationContext
            val date = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss-SSS", Locale.US).format(Date())
            val transport = when(options.getStringExtra("transport") ?: "native") {
                "native" -> "Adaptive-RTP-UDP-RS-FEC"
                "native_smooth" -> "RTP-Smooth-UDP-RS-FEC"
                "tcp" -> "TCP"
                "legacy" -> "UDP-XOR"
                else -> "Unknown-transport"
            }
            val name = "UDP-RDP_${transport}_$date.txt"
            val resolver = app.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
            var out: BufferedWriter? = null
            try {
                val w = checkNotNull(resolver.openOutputStream(uri, "w")).bufferedWriter(Charsets.UTF_8)
                out = w
                w.appendLine("UDP-RDP | Диагностика сессии")
                w.appendLine("Начало: $date")
                w.appendLine("Sender: ${Build.MANUFACTURER} ${Build.MODEL}; Android ${Build.VERSION.RELEASE}; версия ${app.packageManager.getPackageInfo(app.packageName,0).versionName ?: "?"}")
                w.appendLine("Запрошено: ${options.getStringExtra("transport") ?: "native"}; ${options.getStringExtra("codec")}; длинная сторона ${options.getIntExtra("cap",1080)}; ${options.getIntExtra("fps",60)} FPS; ${options.getIntExtra("bitrate",12000000)/1e6} Мбит/с")
                w.appendLine("CBR=${options.getBooleanExtra("cbr",true)}; адаптивный битрейт=${options.getBooleanExtra("adaptive",true)}; звук=${options.getBooleanExtra("audio",false)}; lowLatency=${options.getBooleanExtra("low",true)}; noB=${options.getBooleanExtra("noB",true)}")
                w.appendLine("AF41 requested=${options.getBooleanExtra("videoQos",false)}; Adaptive RTP pacing; legacy forced Smooth uses best effort; probeBaseline=${options.getBooleanExtra("probeBaseline",false)}")
                w.appendLine("Интервал IDR: ${options.getFloatExtra("key",10f)} с")
                w.appendLine("Замеры ТВ примерно раз в секунду. — = нет данных. Время замера относительно начала сессии на ТВ.")
                w.appendLine("Диапазоны в конце файла — минимумы и максимумы интервальных замеров, не отдельных кадров.")
                w.appendLine("# SenderAge: независимые интервалы смартфона; возраст PTS→выход кодера, P95/P99 отдельных кадров; thermal — Android thermal status (0=none). RTT — последний допустимый замер.")
                w.appendLine("# Schema=6. TX: gen;id;ptsUs;queuedUs;sendStartUs;sendEndUs;payloadBytes;key;ok;codecOutputUs;dequeueWaitUs. Все TX timestamps — монотонное время смартфона, мкс. PTS→codecOutput включает захват/ожидание/кодирование; queuedUs−codecOutputUs включает копирование и release буфера; dequeueWaitUs — длительность вызова dequeue, не аппаратное кодирование. SenderNet — независимый секундный интервал.")
                w.appendLine("# Probe: независимый UDP control каждые ~40 мс; sent=id:t0; replies=id:t0:t1(TV):t3; все timestamps мкс monotonic. Ответ без UI-потока. Сопоставлять по id, включая соседние интервалы.")
                w.appendLine("# nativeTx: интервал native TX worker; datagrams/calls — принятые сокетом пакеты/системные вызовы; partial — частичные batch; blocked — EAGAIN/ENOBUFS; maxGapUs — пауза между успешными batch, maxPaceUs — ожидание pacing, trafficClass — фактический IP TOS/TCLASS (-1 недоступно); smoothFrames/fastFrames — выбранные стратегии; pacingRateMbps/batch — последняя скорость отправки и размер пачки. Не измеряет передачу по радио.")
                w.appendLine("# RTP seq holes — предварительные разрывы до учёта поздних пакетов, не окончательные потери; kernel timestamps доступны только при поддержке SO_TIMESTAMPNS. RX/Surface — вывод буфера, не физический показ панели.")
                w.appendLine("# DiscoveryBroadcast=paused; Wi-Fi lock held не гарантирует активацию аппаратного режима. ID-колонки — границы интервала, среднее ID не имеет диагностического смысла.")
                w.appendLine("# Codec callbacks matched по PTS; lateness — положительная задержка относительно запроса render; delivery — время доставки callback. 1% low — оценка по самым длинным интервалам callbacks (минимум 20 интервалов), не физический FPS панели.")
                w.appendLine()
                w.appendLine("№; время (с); интервал (мс); поколение; " + SessionMetrics.labels.joinToString("; "))
                w.flush()
                return SessionReport(app, uri, name, w)
            } catch(t: Throwable) {
                runCatching { out?.close() }
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
        }
    }
    private val start = SystemClock.elapsedRealtime()
    private val metrics = SessionMetrics.Accumulator()
    private var closed = false
    private var failed = false
    private var lastGeneration = -1
    private var receiverInfo = ""

    @Synchronized fun setStream(spec: StreamSpec) {
        if(closed || failed || spec.generation == lastGeneration) return
        lastGeneration = spec.generation
        writeSafely {
            writer.appendLine("# Поток ${spec.generation}: ${spec.width}x${spec.height}, ${spec.fps} FPS, ${spec.codec}, ${spec.transport}, audio=${spec.audio}")
            writer.flush()
        }
    }

    @Synchronized fun noteEncoder(name: String, generation: Int) {
        if(closed || failed) return
        writeSafely { writer.appendLine("# Encoder $generation: $name") }
    }

    @Synchronized fun noteSender(generation: Int, age: SourceAgeWindow.Snapshot, rttUs: Long?, thermal: Int?) {
        if(closed || failed) return
        writeSafely {
            writer.appendLine("# SenderAge t=${fmt((SystemClock.elapsedRealtime()-start)/1000.0)}s gen=$generation n=${age.count} p95=${fmt(age.p95Us?.div(1000.0))}ms p99=${fmt(age.p99Us?.div(1000.0))}ms max=${fmt(age.maxUs?.div(1000.0))}ms stale=${age.stale} rtt=${fmt(rttUs?.div(1000.0))}ms thermal=${thermal ?: "—"}")
            writer.flush()
        }
    }

    @Synchronized fun noteProbe(generation:Int,sent:String,replies:String) {
        if(closed || failed)return
        writeSafely { writer.appendLine("# Probe gen=$generation sent=[$sent] replies=[$replies]") }
    }

    @Synchronized fun noteNetwork(generation:Int, details:String, trace:List<String>) {
        if(closed || failed)return
        writeSafely {
            writer.appendLine("# SenderNet t=${fmt((SystemClock.elapsedRealtime()-start)/1000.0)}s gen=$generation $details")
            trace.forEach { writer.appendLine("# TX $it") }
            writer.flush()
        }
    }

    private var lastDecoderInfo=""
    @Synchronized fun accept(message: JSONObject) {
        if(closed || failed) return
        val tv = message.optString("tvInfo").take(240)
        if(tv.isNotBlank() && tv != receiverInfo) {
            receiverInfo = tv
            writeSafely { writer.appendLine("# Receiver: $tv") }
        }
        val decoder=message.optString("decoderInfo").take(480)
        if(decoder.isNotBlank() && decoder!=lastDecoderInfo) {
            lastDecoderInfo=decoder
            writeSafely { writer.appendLine("# Receiver decoder: $decoder");writer.flush() }
        }
        val receiverError=message.optString("receiverError").take(360)
        if(receiverError.isNotBlank()) writeSafely { writer.appendLine("# Receiver error: $receiverError");writer.flush() }
        val batch = message.optJSONArray("telemetry") ?: return
        for(i in 0 until minOf(batch.length(), 8)) {
            val row = batch.optJSONArray(i) ?: continue
            // Old releases had 27, 31 or 34 metric columns. New schema is append-only.
            if(row.length() !in listOf(4 + SessionMetrics.labels.size, 70, 62, 31, 35, 38)) continue
            val seq = row.optLong(0, -1)
            val elapsed = row.optLong(1, -1)
            val duration = row.optLong(2, -1)
            val generation = row.optInt(3, -1)
            if(seq <= 0 || seq > 100_000_000L || elapsed < 0 || duration <= 0 || generation < 0) continue
            val values = SessionMetrics.labels.indices.map { index ->
                row.optDouble(index+4, Double.NaN).takeIf { it.isFinite() && it >= 0.0 && it <= 1e12 }
            }
            if(!metrics.add(seq, values)) continue
            writeSafely {
                writer.appendLine(listOf(seq.toString(), fmt(elapsed/1000.0), duration.toString(), generation.toString()).joinToString("; ") +
                    "; " + values.joinToString("; ") { fmt(it) })
                writer.flush()
            }
        }
    }

    private inline fun writeSafely(action: () -> Unit) {
        if(failed) return
        try { action() } catch(e: Exception) {
            failed = true
            Log.w("UDP-RDP", "Session report write failed", e)
        }
    }

    @Synchronized fun finish(reason: String): String? {
        if(closed) return null
        closed = true
        try {
            if(!failed) {
                writer.appendLine()
                writer.appendLine("ИТОГ СЕССИИ")
                writer.appendLine("Длительность на смартфоне: ${fmt((SystemClock.elapsedRealtime()-start)/1000.0)} с")
                writer.appendLine("Причина окончания: $reason")
                writer.appendLine("Получено замеров: ${metrics.samples}; пропущено в последовательности: ${metrics.missing}")
                writer.appendLine("Последняя неполная секунда и потерянные финальные UDP-замеры могут отсутствовать.")
                if(metrics.samples == 0L) writer.appendLine("Нет телеметрии ТВ. Проверьте, что обновлены оба приложения.")
                writer.appendLine()
                writer.appendLine("Показатель | минимум — максимум | среднее | число замеров")
                SessionMetrics.labels.zip(metrics.ranges).forEach { (label, range) ->
                    val span = if(range.count > 0) "${fmt(range.min)} — ${fmt(range.max)}" else "—"
                    writer.appendLine("$label | $span | ${fmt(range.mean)} | ${range.count}")
                }
                writer.flush()
            }
        } catch(e: Exception) {
            failed = true
            Log.w("UDP-RDP", "Session report summary failed", e)
        } finally {
            runCatching { writer.close() }.onFailure { failed = true }
        }
        return try {
            val updated = context.contentResolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
            check(updated > 0)
            if(failed) "$name (неполный)" else name
        } catch(e: Exception) {
            Log.e("UDP-RDP", "Could not publish report", e)
            null
        }
    }
}
