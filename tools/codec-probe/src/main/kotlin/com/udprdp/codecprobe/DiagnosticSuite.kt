package com.udprdp.codecprobe
import android.content.Intent
import android.os.SystemClock
import com.udprdp.common.ReceiverOptions

internal object DiagnosticSuite {
    const val MARKER="UDP-RDP-DIAG-1"
    @Volatile private var local=true
    val COUNT get()=LinkedProbePlan.count(local)
    val TOTAL_MS get()=LinkedProbePlan.linkedMs(local)
    @Volatile var sceneView:GameStressView?=null
    @Volatile private var impairmentMode=0
    const val WARMUP_MS=LinkedProbePlan.WARMUP_MS
    @Volatile var status="Готов к запуску"
    @Volatile var remainingMs=TOTAL_MS.toLong()
    fun configure(intent:Intent,index:Int):Intent {
        val s=LinkedProbePlan.at(index)
        val configured=Intent(intent)
        if(local)configured.putExtra("transport",if(LinkedProbePlan.tcp(index))"tcp" else "native")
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
        val s=LinkedProbePlan.at(index)
        return ReceiverOptions(s.tvLow,s.tvSurface,s.tvBalanced,false,false,true)
    }
    fun indexAt(elapsed:Long)=LinkedProbePlan.indexAt(elapsed,local)
    @Synchronized fun impairment(index:Int,enabled:Boolean){val mode=if(local&&enabled)LinkedProbePlan.impairment(index) else 0;if(mode!=impairmentMode){DiagnosticImpairment.setMode(mode);impairmentMode=mode}}
    @Synchronized fun clearImpairment(){if(impairmentMode!=0){DiagnosticImpairment.setMode(0);impairmentMode=0}}
    fun impairmentSample():String {if(!local)return "";val a=DiagnosticImpairment.takeCounters();return " injectMode=$impairmentMode injectDropped=${a[0]} injectReorderedBatches=${a[1]} injectStalls=${a[2]}"}
    fun describe(index:Int)=LinkedProbePlan.describe(index)
    fun stageName(index:Int)=LinkedProbePlan.at(index).id
    fun sceneFailure():String?=SourceGameClock.failure
    fun reset(loopback:Boolean){clearImpairment();local=loopback;status="Подготовка…";remainingMs=LinkedProbePlan.totalMs(local).toLong();SourceGameClock.reset();sceneBegin(SystemClock.elapsedRealtime())}
    fun sceneBegin(now:Long)=SourceGameClock.beginLinked(now,TOTAL_MS.toLong())
    fun sample(dt:Long):String=SourceGameClock.drain(dt)+" sceneDrawCalls="+SourceGameClock.drawCalls+" sceneTriangles="+SourceGameClock.triangles+impairmentSample()
}
