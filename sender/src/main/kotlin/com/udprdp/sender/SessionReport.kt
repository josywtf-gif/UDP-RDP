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
import com.udprdp.common.LiveTestQuality
import com.udprdp.common.FramePacer
import com.udprdp.common.ReportFileName
import com.udprdp.common.StreamSpec
import com.udprdp.common.StreamResolution
import com.udprdp.common.SourceAgeWindow
import com.udprdp.common.ProcessResourceSampler
import org.json.JSONObject
import java.io.BufferedWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Writes an incremental UTF-8 session report into MediaStore Downloads.
 * Producers only enqueue bounded work. Formatting, flushing, summary and
 * MediaStore publication all belong to one background writer.
 */
internal class SessionReport private constructor(
    private val context: Context,
    private val uri: Uri,
    private val initialName: String,
    private val naming: Naming,
    private val writer: BufferedWriter
) {
    companion object {
        private fun fmt(value: Double?): String = if(value == null || !value.isFinite()) "—"
            else String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')

        fun open(context: Context, options: Intent): SessionReport {
            val app = context.applicationContext
            val date = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss-SSS", Locale.US).format(Date())
            val version=app.packageManager.getPackageInfo(app.packageName,0).versionName ?: "unknown"
            val naming=Naming(version,date,options)
            val name=naming.fileName()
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
                if(options.getBooleanExtra("adaptiveFps",false))w.appendLine("Пресет Авто: 30/60 FPS на выводе, согласованный максимум 60 FPS; drop на ТВ может включать намеренный пропуск декодированных кадров.")
                w.appendLine("Запрошено: ${options.getStringExtra("transport") ?: "native"}; ${options.getStringExtra("codec")}; разрешение ${StreamResolution.fromShortEdge(options.getIntExtra("shortEdge",1080)).label}; ${options.getIntExtra("fps",60)} FPS; ${options.getIntExtra("bitrate",12000000)/1e6} Мбит/с")
                w.appendLine("Filename: S=запрошенные настройки смартфона; TV=запрошенные настройки ТВ; E=фактическая конфигурация кодера; MIXED=параметр менялся; REQ=поток не согласован.")
                w.appendLine("Filename flags: LL=low latency; NB=no B frames; RT=realtime; HR=headroom; QP=QP guard; A=async; AF=AF41; SV=SurfaceView; VS=balanced; WH=Wi-Fi high performance; M=mute; OSD=overlay; V=vendor latency; R=operating rate.")
                w.appendLine("CBR=${options.getBooleanExtra("cbr",true)}; выбранный битрейт — фиксированная цель кодера; UDP адаптирует FEC и pacing, но не целевой битрейт; звук=${options.getBooleanExtra("audio",false)}; lowLatency=${options.getBooleanExtra("low",true)}; noB=${options.getBooleanExtra("noB",true)}")
                w.appendLine("Connection: "+(when { options.getBooleanExtra("adbUsb",false)->"ADB USB"; else->"LAN" }))
                w.appendLine("Frame Pacer requested cap: "+FramePacer.normalizeWaitMs(options.getIntExtra("tvPacerWaitMs",FramePacer.AUTO_WAIT_MS)).let { if(it==FramePacer.AUTO_WAIT_MS) { if(options.getBooleanExtra("adbUsb",false))"default (14/15 ms)" else "default (14/17 ms)" } else "$it ms" })
                w.appendLine("Manual tuning requested (0=default, -1=off): CAP=0; operatingRate=0; vendorLatencyMode="+options.getIntExtra("vendorLatencyMode",0)+"; phaseMode="+options.getIntExtra("tvPhaseMode",0)+"; audioTargetMs="+options.getIntExtra("audioTargetMs",0))
                w.appendLine("RTP delta pacing requested (0=auto; Mbps): normal=0; large=0; largeThresholdKiB=128; fast path only; native pressure/slow cadence/deadlines retain priority")
                w.appendLine("AF41 requested=${options.getBooleanExtra("videoQos",false)}; Adaptive RTP pacing")
                w.appendLine("Async encoder requested=${options.getBooleanExtra("asyncEncoder",false)}; callback mode uses event wait instead of dequeue wait.")
                w.appendLine("Audio: Opus 160 kbit/s, 5 ms (negotiated); PCM16 fallback; AudioTX pcmPeak is sampled before compression.")
                w.appendLine("Интервал IDR: ${options.getFloatExtra("key",10f)} с")
                w.appendLine("Замеры ТВ примерно раз в секунду. — = нет данных. Время замера относительно начала сессии на ТВ.")
                w.appendLine("Диапазоны в конце файла — минимумы и максимумы интервальных замеров, не отдельных кадров.")
                w.appendLine("# Resources: CPU % одного логического ядра (может превышать 100%); Java/native heap — не полный RSS процесса; GC интервалы около 5с.")
                w.appendLine("# SenderAge: независимые интервалы смартфона; возраст PTS→выход кодера, P95/P99 отдельных кадров; thermal — Android thermal status (0=none). RTT — последний допустимый замер.")
                if(options.getStringExtra("liveTestId")!=null)w.appendLine("# LIVE_TEST: 20-minute real link; forced report; stage changes are diagnostic-only; LIVE_TEST_TX categories IDR/normal/large = attempts,failures,bytes,maxQueueUs,maxSendUs,maxBytes. Startup samples precede LIVE_TEST_BEGIN; compare stage elapsed time and actual IDR output. IDR probe requests use the existing sync guard; TCP keeps its transport policy.")
                w.appendLine("# Schema=19. Секундная диагностика без покадровой трассировки TX. Возраст PTS→выход кодера включает захват, ожидание и получение буфера; staleDrops=0: отдельный старый кадр не сбрасывает видеопоток; восстановление только после устойчивого накопления задержки.")
                w.appendLine("# SenderNet: preCallbackN/P95Us/P99Us/MaxUs — PTS→callback (захват, кодирование и доставка callback платформой; не чистое время аппаратного кодера); -1 = нет данных. callbackDrainN/P95Us/MaxUs — ожидание от callback кодера до drain (только async, -1 = нет данных).\n# Probe: независимый UDP control примерно каждые 80 мс; агрегированные RTT P95/P99 в SenderNet; LinkDiag — счётчики за окно (matched может относиться к более ранним отправкам), pending/evicted не доказательство потери; -1/null = недоступно. LateProbe — первая задержанная проба >=200мс за окно. outqBytes — снимок локального UDP SIOCOUTQ, не очередь радио. CpuNs — накопленное CPU-время потока; nice — фактический приоритет. apChanged — наблюдаемая смена доступного BSSID, не доказательство roaming; скрытый BSSID = null. TV diagMonoUs — монотонная метка события, senderMonoUs — получение; offsetUs = TV минус sender, оценка не точное время радио. UdpKeySent — успешная передача в сокет, RemoteIdr confirmed — submit декодеру, не физический вывод. Счётчики потерь отчёта уже в итогах.")
                w.appendLine("# nativeTx: интервал native TX worker; datagrams/calls — принятые сокетом пакеты/системные вызовы; partial — частичные batch; blocked — EAGAIN/ENOBUFS; maxGapUs — пауза между успешными batch, maxPaceUs — ожидание pacing, trafficClass — фактический IP TOS/TCLASS (-1 недоступно); smoothFrames/fastFrames — выбранные стратегии; pacingRateMbps/batch — последняя скорость отправки и размер пачки; normalDeltaFrames/largeDeltaFrames — попытки отправки P-кадров; normalDeltaMaxMbps/largeDeltaMaxMbps — максимальная выбранная скорость pacing в интервале (не фактическая пропускная способность, 0 если кадров не было). Не измеряет передачу по радио.")
                w.appendLine("# RTP seq holes — предварительные разрывы до учёта поздних пакетов, не окончательные потери; kernel timestamps доступны только при поддержке SO_TIMESTAMPNS. RX/Surface — вывод буфера, не физический показ панели.")
                w.appendLine("# DiscoveryBroadcast=paused; Wi-Fi lock held не гарантирует активацию аппаратного режима. ID-колонки — границы интервала, среднее ID не имеет диагностического смысла.")
                w.appendLine("# Codec callbacks matched по PTS; lateness — положительная задержка относительно запроса render; delivery — время доставки callback. 1% low — оценка по самым длинным интервалам callbacks (минимум 20 интервалов), не физический FPS панели. При нарушении порядка, потере сопоставления или вытеснении callback 1% low не публикуется. Прямой вывод и вывод по времени — успешные команды release, не фактический показ. Конфликт слота ведёт к прямому выводу. Callback cadence публикуется только при достаточном покрытии и своевременной доставке; release call intervals измеряют завершение вызовов, не панель. Coverage — отношение сопоставлений к запросам в текущем окне, может зависеть от границ окна.")
                w.appendLine()
                w.appendLine("№; время (с); интервал (мс); поколение; " + SessionMetrics.labels.joinToString("; "))
                w.flush()
                return SessionReport(app, uri, name, naming, w)
            } catch(t: Throwable) {
                runCatching { out?.close() }
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
        }
    }
    /** Only the report I/O worker updates this snapshot after open(). */
    private class Naming(private val version:String,private val date:String,options:Intent) {
        private fun flag(value:Boolean)=ReportFileName.flag(value)
        private fun bool(options:Intent,key:String,default:Boolean)=flag(options.getBooleanExtra(key,default))
        private val connection=if(options.getBooleanExtra("adbUsb",false))"ADB-USB" else "WIFI"
        private val liveTest=options.getStringExtra("liveTestId")!=null
        private val requestedTransport=ReportFileName.transport(options.getStringExtra("transport") ?: "native")
        private val requestedCodec=ReportFileName.codec(options.getStringExtra("codec") ?: "")
        private val requestedFps=options.getIntExtra("fps",60)
        private val shortEdge=options.getIntExtra("shortEdge",1080)
        private val resolution=if(shortEdge==0)"NATIVE" else "${shortEdge}p"
        private val bitrate=fmt(options.getIntExtra("bitrate",12000000)/1e6)+"Mbps"
        private val requestedRate=if(options.getBooleanExtra("cbr",true))"CBR" else "VBR"
        private val key="IDR"+fmt(options.getFloatExtra("key",10f).toDouble())+"s"
        private val requestedFit=options.getBooleanExtra("fitDisplayResolution",false)
        private val requestedAudio=options.getBooleanExtra("audio",false)
        private val senderFlags="S-LL"+bool(options,"low",true)+"-NB"+bool(options,"noB",true)+
            "-RT"+bool(options,"realtime",true)+"-HR"+bool(options,"encoder_headroom",false)+
            "-QP"+bool(options,"qpGuard",true)+"-A"+bool(options,"asyncEncoder",true)+"-AF"+bool(options,"videoQos",false)
        private val tvFlags="TV-LL"+bool(options,"tvLow",true)+"-SV"+bool(options,"tvSurface",true)+
            "-VS"+bool(options,"tvBalanced",false)+"-WH"+bool(options,"tvWifiHigh",false)+
            "-M"+bool(options,"tvMute",false)+"-OSD"+bool(options,"tvOverlay",true)+
            FramePacer.normalizeWaitMs(options.getIntExtra("tvPacerWaitMs",FramePacer.AUTO_WAIT_MS)).let { if(it==FramePacer.AUTO_WAIT_MS)"" else "-FP${it}ms" }
        private val dimensions=mutableSetOf<String>()
        private val codecs=mutableSetOf<String>()
        private val fps=mutableSetOf<String>()
        private val transports=mutableSetOf<String>()
        private val encoderModes=mutableSetOf<String>()
        private val rateModes=mutableSetOf<String>()
        private val audioModes=mutableSetOf<String>()
        private var fitApplied:Boolean?=null
        private var audioEnabled=requestedAudio
        fun stream(spec:StreamSpec,fit:Boolean,encoderMode:String,rateMode:String) {
            dimensions.add(ReportFileName.dimensions(spec.width,spec.height))
            codecs.add(ReportFileName.codec(spec.codec));fps.add("${spec.fps}fps")
            transports.add(ReportFileName.transport(spec.transport))
            encoderModes.add(encoderMode);rateModes.add(rateMode);fitApplied=fit
            audioEnabled(spec.audio)
        }
        fun audioEnabled(enabled:Boolean) {
            audioEnabled=enabled
            if(!enabled)audioModes.add("OFF")
        }
        fun audioMode(mode:String){audioModes.add(mode)}
        fun fileName():String {
            fun one(values:Set<String>,fallback:String)=ReportFileName.oneOrMixed(values,fallback)
            val fit=when(fitApplied){true->"FIT-ON";false->"FIT-OFF";null->if(requestedFit)"FIT-REQON" else "FIT-REQOFF"}
            val audio=one(audioModes,if(audioEnabled)"UNCONF" else "OFF")
            return ReportFileName.build(version,date,(if(liveTest)listOf("TEST20") else emptyList())+listOf(connection,one(transports,requestedTransport),resolution,
                one(dimensions,"REQ"),one(fps,"${requestedFps}fps"),bitrate,one(codecs,requestedCodec),
                fit,one(rateModes,requestedRate+"req"),key,"AUD-"+audio,senderFlags,
                "E-"+one(encoderModes,"REQ"),tvFlags))
        }
    }

    private val start = SystemClock.elapsedRealtime()
    private val metrics = SessionMetrics.Accumulator()
    private val liveQuality=LiveTestQuality()
    private var actualFps=0
    private data class Finish(val reason:String,val at:Long,val callback:(String?)->Unit)
    private val events=ArrayBlockingQueue<()->Unit>(128)
    private val dropped=AtomicInteger()
    @Volatile private var finishing:Finish?=null
    private var failed = false
    private var lastGeneration = -1
    private var receiverInfo = ""

    @Synchronized private fun enqueue(action:()->Unit) {
        if(finishing!=null)return
        if(!events.offer(action))dropped.incrementAndGet()
    }

    fun setStream(spec: StreamSpec,fit:Boolean,async:Boolean,qp:Boolean,vendor:Boolean,rate:Int,rateMode:String)=enqueue {
        if(failed || spec.generation == lastGeneration)return@enqueue
        lastGeneration = spec.generation
        actualFps=spec.fps
        naming.stream(spec,fit,"A"+ReportFileName.flag(async)+"-QP"+ReportFileName.flag(qp)+"-V"+ReportFileName.flag(vendor)+"-R"+rate,rateMode)
        writeSafely {
            writer.appendLine("# Поток ${spec.generation}: ${spec.width}x${spec.height}, ${spec.fps} FPS, ${spec.codec}, ${spec.transport}, audio=${spec.audio}")
        }
    }

    fun noteAudioEnabled(enabled:Boolean)=enqueue { naming.audioEnabled(enabled) }
    fun noteAudioMode(mode:String)=enqueue { naming.audioMode(mode) }

    private var resourceSampler:ProcessResourceSampler?=null // I/O worker only
    private var resourceAt=0L
    fun noteResources(generation:Int)=enqueue {
        val now=SystemClock.elapsedRealtime()
        val sampler=resourceSampler
        if(sampler==null){resourceSampler=ProcessResourceSampler();resourceAt=now;return@enqueue}
        val resource=sampler.sample()
        writeSafely{
            writer.appendLine("# Resources gen=$generation dtMs=${now-resourceAt}; cpu=${resource.cpu}; javaMiB=${resource.heapMiB}; nativeMiB=${resource.nativeMiB}; gc=${resource.gc}; gcMs=${resource.gcMs}")
        }
        resourceAt=now
    }

    fun noteEncoder(name: String, generation: Int) {
        val at=SystemClock.elapsedRealtime()-start
        enqueue {
            if(failed)return@enqueue
            liveQuality.event(name)
            writeSafely { writer.appendLine("# Encoder $generation: $name; reportTms=$at") }
        }
    }

    fun noteSender(generation: Int, age: SourceAgeWindow.Snapshot, rttUs: Long?, thermal: Int?) {
        val at=SystemClock.elapsedRealtime()
        enqueue {
        if(failed)return@enqueue
        writeSafely {
            writer.appendLine("# SenderAge t=${fmt((at-start)/1000.0)}s gen=$generation n=${age.count} p95=${fmt(age.p95Us?.div(1000.0))}ms p99=${fmt(age.p99Us?.div(1000.0))}ms max=${fmt(age.maxUs?.div(1000.0))}ms stale=${age.stale} rtt=${fmt(rttUs?.div(1000.0))}ms thermal=${thermal ?: "—"}")
        }
    }

    }
    fun noteNetwork(generation:Int, details:String) {
        val at=SystemClock.elapsedRealtime()
        enqueue {
        if(failed)return@enqueue
        writeSafely {
            writer.appendLine("# SenderNet t=${fmt((at-start)/1000.0)}s gen=$generation $details")
        }
    }

    }
    private var lastDecoderInfo=""
    fun accept(message: JSONObject)=enqueue {
        if(failed)return@enqueue
        val tv = message.optString("tvInfo").take(240)
        if(tv.isNotBlank() && tv != receiverInfo) {
            receiverInfo = tv
            writeSafely { writer.appendLine("# Receiver: $tv") }
        }
        val decoder=message.optString("decoderInfo").take(480)
        if(decoder.isNotBlank() && decoder!=lastDecoderInfo) {
            lastDecoderInfo=decoder
            writeSafely { writer.appendLine("# Receiver decoder: $decoder") }
        }
        val receiverError=message.optString("receiverError").take(360)
        if(receiverError.isNotBlank()) writeSafely { writer.appendLine("# Receiver error: $receiverError") }
        val batch = message.optJSONArray("telemetry") ?: return@enqueue
        for(i in 0 until minOf(batch.length(), 8)) {
            val row = batch.optJSONArray(i) ?: continue
            // Old releases had 27, 31 or 34 metric columns. New schema is append-only.
            if(row.length() !in listOf(4 + SessionMetrics.labels.size, 4 + SessionMetrics.labels.size - 4, 4 + SessionMetrics.labels.size - 8, 4 + SessionMetrics.labels.size - 12, 4 + SessionMetrics.labels.size - 16, 4 + SessionMetrics.labels.size - 20, 4 + SessionMetrics.labels.size - 24, 93, 90, 88, 81, 70, 62, 31, 35, 38)) continue
            val seq = row.optLong(0, -1)
            val elapsed = row.optLong(1, -1)
            val duration = row.optLong(2, -1)
            val generation = row.optInt(3, -1)
            if(seq <= 0 || seq > 100_000_000L || elapsed < 0 || duration <= 0 || generation < 0) continue
            val values = SessionMetrics.labels.indices.map { index ->
                row.optDouble(index+4, Double.NaN).takeIf { it.isFinite() && it >= 0.0 && it <= 1e12 }
            }
            if(!metrics.add(seq, values)) continue
            liveQuality.sample(values[2],values[97],values[14],actualFps)
            writeSafely {
                writer.appendLine(listOf(seq.toString(), fmt(elapsed/1000.0), duration.toString(), generation.toString()).joinToString("; ") +
                    "; " + values.joinToString("; ") { fmt(it) })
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

    // Never block a media/control thread or Activity teardown on storage.
    @Synchronized fun finish(reason:String,callback:(String?)->Unit) {
        if(finishing==null)finishing=Finish(reason,SystemClock.elapsedRealtime(),callback)
    }

    @Suppress("unused")
    private val worker=thread(name="session-report-io") {
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
        var flushed=SystemClock.elapsedRealtime()
        while(true){
            val action=events.poll(100,TimeUnit.MILLISECONDS)
            if(action!=null)writeSafely { action() }
            val now=SystemClock.elapsedRealtime()
            if(now-flushed>=1000){writeSafely { writer.flush() };flushed=now}
            val end=finishing
            if(end!=null&&events.isEmpty()){
                val saved=publish(end)
                runCatching { end.callback(saved) }
                break
            }
        }
    }

    private fun publish(end:Finish):String? {
        try {
            if(!failed) {
                writer.appendLine()
                writer.appendLine("ИТОГ СЕССИИ")
                writer.appendLine("Длительность на смартфоне: ${fmt((end.at-start)/1000.0)} с")
                writer.appendLine("Причина окончания: ${end.reason}")
                writer.appendLine("Report queue: dropped events=${dropped.get()}")
                liveQuality.summary(end.reason.startsWith("LIVE_TEST_COMPLETE"),metrics.missing,dropped.get())?.let{writer.appendLine(it)}
                writer.appendLine("Получено замеров: ${metrics.samples}; пропущено в последовательности: ${metrics.missing}")
                writer.appendLine("Последняя неполная секунда и потерянные финальные UDP-замеры могут отсутствовать.")
                if(metrics.samples == 0L) writer.appendLine("Нет телеметрии ТВ. Проверьте, что обновлены оба приложения.")
                writer.appendLine()
                writer.appendLine("Показатель | минимум — максимум | среднее | число замеров")
                SessionMetrics.labels.zip(metrics.ranges).forEach { (label, range) ->
                    val span = if(range.count > 0) "${fmt(range.min)} — ${fmt(range.max)}" else "—"
                    writer.appendLine("$label | $span | ${fmt(range.mean)} | ${range.count}")
                }
            }
        } catch(e: Exception) {
            failed = true
            Log.w("UDP-RDP", "Session report summary failed", e)
        } finally {
            runCatching { writer.close() }.onFailure { failed = true }
        }
        return try {
            val resolver=context.contentResolver
            val finalName=naming.fileName()
            // Renaming is best effort; a storage-provider failure must not
            // prevent the original pending report from being published.
            if(finalName!=initialName)runCatching {
                check(resolver.update(uri,ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME,finalName)
                },null,null)>0)
            }.onFailure { Log.w("UDP-RDP","Report rename failed",it) }
            val updated = resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
            check(updated > 0)
            val savedName=runCatching {
                resolver.query(uri,arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),null,null,null)?.use { cursor ->
                    if(cursor.moveToFirst())cursor.getString(0) else null
                }
            }.getOrNull() ?: initialName
            if(failed) "$savedName (неполный)" else savedName
        } catch(e: Exception) {
            Log.e("UDP-RDP", "Could not publish report", e)
            null
        }
    }
}
