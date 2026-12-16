package com.udprdp.codecprobe
import android.content.Intent
import android.os.SystemClock
import com.udprdp.common.ReceiverOptions

internal object DiagnosticSuite {
    const val MARKER="UDP-RDP-DIAG-1"
    @Volatile private var local=true
    @Volatile var pframe=false; private set
    val orAb get()=pframe&&local
    val COUNT get()=if(orAb)LinkedProbePlan.LTR_COUNT else if(pframe)LinkedProbePlan.PFRAME_COUNT else LinkedProbePlan.count(local)
    val TOTAL_MS get()=if(orAb)LinkedProbePlan.LTR_MS else if(pframe)LinkedProbePlan.PFRAME_MS else LinkedProbePlan.linkedMs(local)
    private fun stage(index:Int)=if(orAb)LinkedProbePlan.ltrStage(index) else if(pframe)LinkedProbePlan.pframeStage() else LinkedProbePlan.at(index)
    fun operatingRate(index:Int):Int=stage(index).rate
    fun multiLtr(index:Int):Boolean=orAb&&LinkedProbePlan.multiLtr(index)
    val ltrReceipt=LinkedProbePlan.LtrReceipt()
    fun receiptMode(generation:Int):Int=ltrReceipt.mode(generation)
    fun ltrMode(index:Int):Int=if(orAb)LinkedProbePlan.ltrMode(index) else 0
    fun startLtrGeneration(generation:Int,index:Int){ltrReceipt.start(generation,ltrMode(index))}
    fun tailBudget(mode:Int,clean:Boolean,key:Boolean,bytes:Int,tail:Int,originalUs:Int)=
        LinkedProbePlan.tailBudget(mode,clean,key,bytes,tail,originalUs)
    // Loopback-only proof of a locally discarded, numbered series. Not a new wire message.
    private data class LocalSeries(val generation:Int,val before:Int,val after:Int,val count:Int,val resetAt:Long)
    private var series:LocalSeries?=null
    @Synchronized fun clearSeries(){series=null;DiagnosticImpairment.clearLocalSeries()}
    @Synchronized fun publishSeries(index:Int,token:Int,generation:Int,before:Int,after:Int,count:Int,resetAt:Long){
        series=LocalSeries(generation,before,after,count,resetAt)
        if(orAb&&LinkedProbePlan.fastLtr(index)){
            val ttl=(120L-(SystemClock.elapsedRealtime()-resetAt)).coerceIn(0L,120L)
            DiagnosticImpairment.publishLocalSeries(token,before,after,count,ttl.toInt())
        }
    }
    @Synchronized fun consumeSeries(generation:Int,previous:Int,successor:Int,lost:Int,now:Long):Long?{
        val s=series ?: return null
        if(!LinkedProbePlan.exactSeries(s.generation,s.before,s.after,s.count,s.resetAt,generation,previous,successor,lost,now))return null
        clearSeries()
        return s.resetAt
    }
    fun orElapsed(index:Int,readyElapsed:Long)=LinkedProbePlan.orElapsed(index,readyElapsed)
    fun orNext(index:Int,readyElapsed:Long)=LinkedProbePlan.orNext(index,readyElapsed)
    @Volatile var sceneView:GameStressView?=null
    @Volatile private var impairmentMode=0
    const val WARMUP_MS=LinkedProbePlan.WARMUP_MS
    @Volatile var status="Готов к запуску"
    @Volatile var remainingMs=TOTAL_MS.toLong()
    fun configure(intent:Intent,index:Int):Intent {
        val s=stage(index)
        val configured=Intent(intent)
        if(local&&!pframe)configured.putExtra("transport",if(LinkedProbePlan.tcp(index))"tcp" else "native")
        if(pframe)configured.putExtra("transport","native").putExtra("wifiBitrateCeiling",10_000_000).putExtra("encoderCap",s.cap).putExtra("encoderRate",s.rate)
        return configured.putExtra("codec",s.mime).putExtra("shortEdge",s.edge).putExtra("fps",s.fps)
            .putExtra("bitrate",s.mbps*1_000_000).putExtra("key",s.idr.toFloat()).putExtra("asyncEncoder",s.async)
            .putExtra("encoder_headroom",s.headroom).putExtra("cbr",s.cbr).putExtra("audio",s.audio)
            .putExtra("low",true).putExtra("noB",true).putExtra("realtime",true).putExtra("qpGuard",s.qp)
            .putExtra("diagCap",s.cap).putExtra("diagRate",s.rate).putExtra("diagVendor",s.vendor)
            .putExtra("diagStdLL",s.stdLL).putExtra("diagLatency",s.latency).putExtra("diagPriority",s.priority)
            .putExtra("videoQos",false).putExtra("tvLow",s.tvLow).putExtra("tvSurface",s.tvSurface)
            .putExtra("tvBalanced",s.tvBalanced).putExtra("tvWifiHigh",false).putExtra("tvMute",false)
            .putExtra("tvOverlay",true).putExtra("saveReport",true).putExtra("fitDisplayResolution",false)
    }
    fun receiverOptions(index:Int):ReceiverOptions {
        val s=stage(index)
        return ReceiverOptions(s.tvLow,s.tvSurface,s.tvBalanced,false,false,true)
    }
    fun indexAt(elapsed:Long)=if(pframe)LinkedProbePlan.pframeIndex(elapsed) else LinkedProbePlan.indexAt(elapsed,local)
    fun applyPframe(index:Int){if(pframe)DiagnosticImpairment.setPframeMode(if(orAb)0 else LinkedProbePlan.pframeMode(index))}
    fun clearPframe(){if(pframe)DiagnosticImpairment.setPframeMode(-1)}
    fun pframePhase(elapsed:Long)=if(elapsed%LinkedProbePlan.PFRAME_SLOT_MS<10_000)"WARMUP" else "MEASURE"
    @Synchronized fun impairment(index:Int,enabled:Boolean){val mode=if(local&&!pframe&&enabled)LinkedProbePlan.impairment(index) else 0;if(mode!=impairmentMode){DiagnosticImpairment.setMode(mode);impairmentMode=mode}}
    @Synchronized fun clearImpairment(){if(impairmentMode!=0){DiagnosticImpairment.setMode(0);impairmentMode=0}}
    fun impairmentSample():String {if(!local)return "";val a=DiagnosticImpairment.takeCounters();return " injectMode=$impairmentMode injectDropped=${a[0]} injectReorderedBatches=${a[1]} injectStalls=${a[2]}"}
    fun describe(index:Int)=if(orAb)"LTRFASTUSE LOOPBACK "+stageName(index)+" AVC 1920x1080 60fps CBR10 LTR GOP=-1 CAP70; AUTO TX; FAST exact gap proof; early USE / same-slot repeat / independent FIFO tail 30ms by stage; 10s warmup/50s measured after ready" else if(pframe)"PFRAME WIFI "+stageName(index)+" AVC 1920x1080 60fps CBR10 LTR GOP=-1 CAP70 OR90; changes only >=128KiB UDP non-key AU" else LinkedProbePlan.describe(index)
    fun stageName(index:Int)=if(orAb)stage(index).id else if(pframe)LinkedProbePlan.pframeName(index) else LinkedProbePlan.at(index).id
    fun sceneFailure():String?=SourceGameClock.failure
    fun reset(loopback:Boolean,largeP:Boolean=false){clearImpairment();clearSeries();ltrReceipt.start(-1,0);DiagnosticImpairment.setPframeMode(-1);local=loopback;pframe=largeP;status="Подготовка…";remainingMs=if(pframe)TOTAL_MS.toLong() else LinkedProbePlan.totalMs(local).toLong();SourceGameClock.reset();sceneBegin(SystemClock.elapsedRealtime())}
    fun sceneBegin(now:Long)=SourceGameClock.beginLinked(now,if(orAb)LinkedProbePlan.OR_SLOT_MS.toLong() else TOTAL_MS.toLong())
    fun sample(dt:Long):String=SourceGameClock.drain(dt)+" sceneDrawCalls="+SourceGameClock.drawCalls+" sceneTriangles="+SourceGameClock.triangles+impairmentSample()
}
