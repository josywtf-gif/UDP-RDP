package com.udprdp.codecprobe

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.BatteryManager
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.Surface

/** Four sequential consumers of one existing projection, before network/decoder startup. */
internal class DiagnosticIsolation(
    private val context:Context,private val handler:Handler,private val display:VirtualDisplay,
    private val width:Int,private val height:Int,private val note:(String)->Unit,
    private val failed:(Exception)->Unit,private val complete:()->Unit
){
    private val names=arrayOf("SCENE_ONLY","CAPTURE_ONLY","CAPTURE_ENCODER","DIRECT_EGL_ENCODER")
    private var stage=0
    private var start=0L
    private var last=0L
    private var cpu=0L
    private var measuring=false
    private var closed=false
    private var stageStatus="OBSERVED"
    private var reader:ImageReader?=null
    private var codec:MediaCodec?=null
    private var input:Surface?=null
    private var started=false
    private var direct=false
    private var window=SourceProbeWindow(60)
    private var measuredFrames=0L
    private var observedFrames=0L
    private var sceneMeasured=false
    private val view get()=DiagnosticSuite.sceneView
    fun start(){note("ISOLATION_BEGIN stages=4 slotMs="+LinkedProbePlan.ISOLATION_SLOT_MS+" canvas=${width}x$height; tone playback active; no transport/decoder; capture-only acquireLatest may skip; PTS clock assumption");next()}
    private fun next(){
        try{
            start=SystemClock.elapsedRealtime();last=start;cpu=android.os.Process.getElapsedCpuTime()
            measuring=false;stageStatus="OBSERVED";window=SourceProbeWindow(60);measuredFrames=0;observedFrames=0;sceneMeasured=false
            SourceGameClock.beginLinked(start,LinkedProbePlan.ISOLATION_SLOT_MS.toLong())
            note("ISOLATION_STAGE_BEGIN index=${stage+1} name=${names[stage]}")
            when(stage){
                0->display.surface=null
                1->{
                    val r=ImageReader.newInstance(width,height,PixelFormat.RGBA_8888,2);reader=r
                    r.setOnImageAvailableListener({source->
                        if(reader===source&&!closed)try{source.acquireLatestImage()?.use{image->observe(image.timestamp/1000,0,false)}}
                        catch(e:Exception){fatal(e)}
                    },handler)
                    display.surface=r.surface
                }
                else->{
                    try{
                        val profile=SourceProbeProfile.REFERENCE
                        val c=SourceProbeCodec.create(profile,width,height,profile.requestedRate(),profile.maxFps(),object:MediaCodec.Callback(){
                            override fun onInputBufferAvailable(c:MediaCodec,index:Int){}
                            override fun onOutputFormatChanged(c:MediaCodec,f:MediaFormat){if(codec===c)note("ISOLATION_OUTPUT $f")}
                            override fun onError(c:MediaCodec,e:MediaCodec.CodecException){if(codec===c&&!closed)fatal(e)}
                            override fun onOutputBufferAvailable(c:MediaCodec,index:Int,info:MediaCodec.BufferInfo){
                                if(codec!==c||closed)return
                                try{
                                    if(info.size>0&&info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0){
                                        if(info.flags and MediaCodec.BUFFER_FLAG_PARTIAL_FRAME!=0)window.partial()
                                        else observe(info.presentationTimeUs,info.size,info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME!=0)
                                    }
                                    c.releaseOutputBuffer(index,false)
                                }catch(e:Exception){fatal(e)}
                            }
                        },handler){note("ISOLATION_CODEC $it")}
                        codec=c;input=c.createInputSurface();c.start();started=true
                        note("ISOLATION_INPUT "+c.inputFormat)
                        if(stage==2)display.surface=input
                        else {
                            val v=view ?: error("No active 3D view")
                            if(!v.directTarget(requireNotNull(input),width,height)){
                                stageStatus="UNSUPPORTED";note("ISOLATION_DIRECT_UNSUPPORTED "+v.directError());release()
                            }else direct=true
                        }
                    }catch(e:SourceProbeCodec.UnsupportedProfile){stageStatus="UNSUPPORTED";note("ISOLATION_UNSUPPORTED "+e.message);release()}
                    catch(e:IllegalArgumentException){stageStatus="UNSUPPORTED";note("ISOLATION_CONFIG_REJECTED "+e.message);release()}
                    catch(e:MediaCodec.CodecException){stageStatus="FAIL";note("ISOLATION_CODEC_FAILED "+e.diagnosticInfo);release()}
                }
            }
            handler.postDelayed(tick,1000)
        }catch(e:Exception){fatal(e)}
    }
    private fun observe(pts:Long,bytes:Int,key:Boolean){observedFrames++;if(measuring)measuredFrames++;window.observe(System.nanoTime()/1000,pts,bytes,key)}
    private val tick=object:Runnable{
        override fun run(){
            if(closed)return
            try{
                val now=SystemClock.elapsedRealtime()
                val hz=context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate
                val thermal=context.getSystemService(PowerManager::class.java).currentThermalStatus
                val battery=context.registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val temp=battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Int.MIN_VALUE)?:Int.MIN_VALUE
                val level=battery?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1)?:-1
                val scale=battery?.getIntExtra(BatteryManager.EXTRA_SCALE,-1)?:-1
                val pct=if(level>=0&&scale>0)100*level/scale else -1
                check(hz!=null&&SourceProbeProfile.matchesHz(hz)){"ISOLATION_HZ_STOP $hz"}
                check(thermal<PowerManager.THERMAL_STATUS_SEVERE&&temp<450&&(pct<0||pct>15)){"ISOLATION_THERMAL_OR_BATTERY_STOP"}
                check(SourceGameClock.failure==null){"ISOLATION_3D_FAILED "+SourceGameClock.failure}
                if(direct&&view?.directError()!=null){stageStatus="FAIL";note("ISOLATION_DIRECT_FAILED "+view?.directError());release()}
                val dt=(now-last).coerceAtLeast(1)
                val elapsed=now-start
                if(measuring&&SourceGameClock.hasFrames())sceneMeasured=true
                val scene=SourceGameClock.drain(dt)
                val currentCpu=android.os.Process.getElapsedCpuTime()
                val sample=if(stage==0||stageStatus!="OBSERVED")"consumer=not_measured" else window.snapshot(System.nanoTime()/1000,dt)
                note("ISOLATION_WINDOW index=${stage+1} phase=${if(measuring)"MEASURE" else "WARMUP"} elapsedMs=$elapsed hz=$hz thermal=$thermal batteryTempDeciC=$temp batteryPct=$pct cpuOneCorePct=${100.0*(currentCpu-cpu)/dt} $scene $sample "+(if(stage==3)view?.directSample().orEmpty() else ""))
                last=now;cpu=currentCpu
                if(!measuring&&elapsed>=LinkedProbePlan.WARMUP_MS){measuring=true;window=SourceProbeWindow(60);measuredFrames=0}
                DiagnosticSuite.status="Изоляция ${stage+1}/4 · ${names[stage]} · ${if(measuring)"Измерение" else "Прогрев"}"
                DiagnosticSuite.remainingMs=(LinkedProbePlan.ISOLATION_MS-stage*LinkedProbePlan.ISOLATION_SLOT_MS-elapsed).coerceAtLeast(0L)+DiagnosticSuite.TOTAL_MS
                if(elapsed>=LinkedProbePlan.ISOLATION_SLOT_MS){
                    if(stageStatus=="OBSERVED"&&(!sceneMeasured||(stage>0&&measuredFrames==0L)))stageStatus="FAIL"
                    note("ISOLATION_STAGE_END index=${stage+1} name=${names[stage]} status=$stageStatus measuredFrames=$measuredFrames observedFrames=$observedFrames "+(if(stage==0)"scene-only; submission not physical presentation" else window.summary()))
                    release()
                    if(++stage==names.size){closed=true;note("ISOLATION_COMPLETE; statuses are evidence not quality PASS");complete();return}
                    next();return
                }
                handler.postDelayed(this, minOf(1000L,(LinkedProbePlan.ISOLATION_SLOT_MS-elapsed).coerceAtLeast(1L)))
            }catch(e:Exception){fatal(e)}
        }
    }
    private fun release(){
        display.surface=null
        if(direct){
            direct=false
            check(view?.directTarget(null,0,0)==true){"GL direct detach failed"}
        }
        val c=codec;codec=null
        val wasStarted=started;started=false
        try{if(c!=null){try{if(wasStarted)c.stop()}finally{c.release()}}}
        finally{reader?.close();reader=null;input?.release();input=null}
    }
    fun close(){
        if(closed)return
        closed=true;handler.removeCallbacks(tick)
        note("ISOLATION_PARTIAL index=${stage+1} name=${names.getOrNull(stage)}")
        try{release()}catch(e:Exception){
            note("ISOLATION_CLEANUP_FAILED "+e.message)
            val c=codec;codec=null;runCatching{c?.release()};runCatching{input?.release()};input=null;runCatching{reader?.close()};reader=null
        }
    }
    private fun fatal(e:Exception){if(closed)return;close();failed(e)}
}
