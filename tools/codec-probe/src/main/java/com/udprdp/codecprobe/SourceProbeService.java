package com.udprdp.codecprobe;
import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.hardware.display.*;
import android.media.*;
import android.media.projection.*;
import android.os.*;
import android.view.*;
import java.io.*;

/** Opt-in, bounded foreground test. No network, decoder, audio or saved pixels. */
public final class SourceProbeService extends Service {
    static final String STOP="com.udprdp.codecprobe.STOP_SOURCE";
    static volatile boolean running;
    static volatile String burstReport;
    static volatile String status="Готов к тесту",hud="Подготовка";
    private HandlerThread thread;
    private Handler h;
    private MediaProjection projection;
    private VirtualDisplay display;
    private MediaCodec codec;
    private Surface input;
    private ImageReader reader;
    private PrintWriter out;
    private SourceProbeWindow window=new SourceProbeWindow();
    private boolean measuring,skipped;
    private long lastCpuMs;
    private int completed,unsupported,failed,modeMatchedWindows,modeMismatchedWindows;
    private float minHz,maxHz;
    private int dpi;
    private int stage;
    private boolean vbvTest;
    private EncoderSweepPlan.Scene scene;
    private EncoderSweepPlan.Trace trace;
    private boolean qpStatsAvailable,qpStatsFailed;
    private int stageCount(){return vbvTest?EncoderSweepPlan.count():SourceProbeProfile.AUTO_COUNT;}
    private int slotSeconds(){return vbvTest?EncoderSweepPlan.SLOT_SECONDS:SourceProbeProfile.durationSeconds(stage);}
    private SourceProbeProfile stageProfile(){return vbvTest?SourceProbeProfile.P1080_16_9:SourceProbeProfile.autoStage(stage);}
    private int stageFps(){return vbvTest?EncoderSweepPlan.at(stage).fps:profile.fps();}
    private int stageWidth(){return vbvTest?EncoderSweepPlan.at(stage).width:profile.width();}
    private int stageHeight(){return vbvTest?EncoderSweepPlan.at(stage).height:profile.height();}
    private int stageBitrate(){return vbvTest?EncoderSweepPlan.at(stage).bitrate:profile.bitrate();}
    private String stageLabel(){return vbvTest?EncoderSweepPlan.at(stage).label:profile.id;}
    private void beginScene(){if(vbvTest)SourceGameClock.beginLinked(stageOrigin,(stageCount()-stage)*60000L);else SourceGameClock.begin(stageOrigin,stage);}
    private long suiteStart,stageOrigin;
    private SharedPreferences checkpoint;
    private long bestCapScore=Long.MAX_VALUE,bestRateScore=Long.MAX_VALUE;
    private int bestCap=70,bestRate=90;
    private String reportName;
    private long start,last;
    private SourceProbeProfile profile;
    private static final int DURATION=SourceProbeProfile.AUTO_SECONDS;
    private int width,height;
    private boolean done,codecStarted,firstOutputLogged,syncAttempted;
    private long syncRequestedUs,nextKeyAfterRequestUs;
    private final MediaProjection.Callback projectionCallback=new MediaProjection.Callback(){
        @Override public void onStop(){finish("projection stopped");}
        @Override public void onCapturedContentResize(int w,int h){note("CAPTURE_RESIZE "+w+"x"+h+" fixed stage canvas");}
        @Override public void onCapturedContentVisibilityChanged(boolean visible){note("CAPTURE_VISIBLE "+visible);}
    };
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent i,int flags,int id){
        if(i==null){stopSelf();return START_NOT_STICKY;}
        if(STOP.equals(i.getAction())){if(h!=null)h.post(()->finish("user stop"));else stopSelf();return START_NOT_STICKY;}
        if(running)return START_NOT_STICKY;
        Intent permission=i.getParcelableExtra("permission");
        vbvTest=i.getBooleanExtra("vbvTest",false);stage=0;profile=stageProfile();window=new SourceProbeWindow(stageFps());
        if(permission==null){stopSelf();return START_NOT_STICKY;}
        try{
            NotificationManager nm=getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("source-probe","Source probe",NotificationManager.IMPORTANCE_LOW));
            PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,SourceProbeService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            PendingIntent open=PendingIntent.getActivity(this,2,new Intent(this,ProbeActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            Notification n=new Notification.Builder(this,"source-probe").setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle(vbvTest?"UDP-RDP: FRAME CONTROL":"UDP-RDP: тест задержки").setContentText("Только 60 Гц. Не сворачивайте приложение.")
                .setOngoing(true).setContentIntent(open).addAction(new Notification.Action.Builder((android.graphics.drawable.Icon)null,"Остановить",stop).build()).build();
            startForeground(61,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            running=true;status="Подготовка "+profile.id;hud="Подготовка";
            thread=new HandlerThread("source-probe",android.os.Process.THREAD_PRIORITY_DISPLAY);thread.start();h=new Handler(thread.getLooper());
            h.post(()->begin(permission));
        }catch(Exception e){android.util.Log.e("SourceProbe","start failed",e);status="FAILED "+e;running=false;stopSelf();}
        return START_NOT_STICKY;
    }
    private void begin(Intent permission){
        try{
            File dir=new File(getFilesDir(),"source-reports");
            if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("report directory");
            if(vbvTest){stage=0;reportName=EncoderSweepPlan.PREFIX+System.currentTimeMillis()+".txt";}
            else {
            checkpoint=getSharedPreferences("source-extreme60-v11",MODE_PRIVATE);
            stage=checkpoint.getInt("next",0);
            reportName=checkpoint.getString("report",null);
            if(stage<0||stage>=SourceProbeProfile.AUTO_COUNT||reportName==null){
                stage=0;reportName="source-qualcomm60-extreme-"+System.currentTimeMillis()+".txt";
                if(!checkpoint.edit().clear().putInt("next",0).putString("report",reportName).commit())throw new IOException("checkpoint init");
            }
            File report=new File(dir,reportName);
            if(stage>0&&!report.isFile())throw new IOException("Checkpoint report missing");
            bestCap=checkpoint.getInt("cap",70);bestRate=checkpoint.getInt("rate",90);
            bestCapScore=checkpoint.getLong("capScore",Long.MAX_VALUE);bestRateScore=checkpoint.getLong("rateScore",Long.MAX_VALUE);
            completed=checkpoint.getInt("completed",0);unsupported=checkpoint.getInt("unsupported",0);failed=checkpoint.getInt("failed",0);
            }
            profile=stageProfile();
            File report=new File(dir,reportName);
            out=new PrintWriter(new BufferedWriter(new FileWriter(report,!vbvTest)));
            if(vbvTest)burstReport=reportName;
            width=stageWidth();height=stageHeight();
            dpi=getResources().getDisplayMetrics().densityDpi;
            suiteStart=SystemClock.elapsedRealtime();
            note("W05-DIAG-010 "+Build.MANUFACTURER+" "+Build.MODEL+" API "+Build.VERSION.SDK_INT+" profile="+(vbvTest?"p-min24-32":"qualcomm60-extreme")+" duration="+(vbvTest?EncoderSweepPlan.seconds():DURATION)+" size="+width+"x"+height+" dpi="+dpi);
            note("SESSION_BEGIN epoch="+System.currentTimeMillis()+" resumeIndex="+(stage+1)+" report="+reportName+" bestCap="+bestCap+" bestRate="+bestRate);
            note("DEVICE build="+Build.FINGERPRINT+" hardware="+Build.HARDWARE+" soc="+(Build.VERSION.SDK_INT>=31?Build.SOC_MODEL:"unknown"));
            note("THERMAL_POLICY no cooling slots; stop at severe or higher, reported battery >=45 C or charge <=15%; "+(vbvTest?"new run starts at baseline":"restart unfinished stage"));
            Display initial=getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            if(initial==null||!SourceProbeProfile.matchesHz(initial.getRefreshRate())){finish("HZ_STOP: установите 60 Гц вручную");return;}
            note("PTS age assumes nanoTime clock as in sender; includes capture/encode/callback. No saved pixels or source recovery. Canvas fixed within each stage; use landscape.");
            projection=getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK,permission);
            if(projection==null)throw new IllegalStateException("MediaProjection unavailable");
            projection.registerCallback(projectionCallback,h);
            note("AUTO_PLAN stages="+stageCount()+" slotSeconds="+SourceProbeProfile.SLOT_SECONDS+" warmupSeconds="+SourceProbeProfile.WARMUP_SECONDS+"; manual physical 60 Hz only; "+(vbvTest?"mirrored A/B pairs for six profiles":"control after three variants; final repeat CAP/rate candidates")+"; one projection/display per session");
            if(vbvTest){
                note("BURST_PLAN Diagnostics-32 AVC CBR six exact 16:9 default custom profiles; P_MIN24 vs control, twice each; LTR1 GOP=-1. Quality NOT_MEASURED.");
                note("FRAME_INFO all outputs including warmup; timestamps in monotonic us. picture 0 unknown 1 I 2 P 3 B; qp -1 unavailable. key is buffer flag. PTS association with GL draw start is approximate.");
                note("BURST_RULE measured by PTS after 10s; threshold >=131072 B. CUT uses first second after city. Check FPS, key sizes, actual bitrate and both controls before interpreting sizeResult.");
                for(int n=0;n<EncoderSweepPlan.count();n++){EncoderSweepPlan.Stage plan=EncoderSweepPlan.at(n);note("PLAN "+(n+1)+" "+plan.label+" size="+plan.width+"x"+plan.height+" fps="+plan.fps+" bitrate="+plan.bitrate+" cap="+plan.cap+" rate="+plan.rate);}
            }
            note("DISPLAY_POLICY manual 60 Hz only; never change settings; abort on any sampled mismatch; "+(vbvTest?"fresh series on next launch":"resume with fresh capture consent"));
            Display physical=getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            if(physical!=null)for(Display.Mode m:physical.getSupportedModes())note("DISPLAY_MODE id="+m.getModeId()+" size="+m.getPhysicalWidth()+"x"+m.getPhysicalHeight()+" hz="+m.getRefreshRate());
            note("CADENCE bins=interval/targetPeriod:<0.75/0.75..1.25/>1.25..1.5/>1.5; target=0 capture only; fpsOutsideTarget1 uses abs(fps-target)>1, dt>=500ms");
            display=projection.createVirtualDisplay("UDP-RDP source probe",width,height,dpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,null,new VirtualDisplay.Callback(){
                @Override public void onPaused(){note("VD_PAUSED");}
                @Override public void onResumed(){note("VD_RESUMED");}
                @Override public void onStopped(){note("VD_STOPPED");}
            },h);
            if(display==null)throw new IllegalStateException("VirtualDisplay unavailable");
            note("WORKLOAD game3d-v4-extreme GLES2 repeat60s native viewport; 56 vehicles, 44x46 rounded mesh, 2048 texture, twelve dynamic lights, blended particles; target 1571916 submitted triangles/frame vs 3163212 ULTRA; submitted frames, not physical presentation; cpuOneCorePct includes renderer; GPU utilization not measured");
            if(vbvTest)for(int k=0;k<EncoderSweepPlan.cuts();k++)
                note("CUT_PLAN holdMs="+EncoderSweepPlan.holdMs(k)+" cityMs="+EncoderSweepPlan.cutMs(k));
            startStage();
            h.postDelayed(tick,1000);
        }catch(Exception e){finish("FAILED "+e);}
    }
    private void prepareConsumer() throws Exception {
        if(profile==SourceProbeProfile.CAPTURE_ONLY){
            reader=ImageReader.newInstance(width,height,PixelFormat.RGBA_8888,2);
            reader.setOnImageAvailableListener(r->{
                if(done||r!=reader)return;
                try(Image image=r.acquireLatestImage()){
                    if(image!=null&&start>0)window.observe(System.nanoTime()/1000,image.getTimestamp()/1000,0,false);
                }catch(Exception e){finish("ImageReader FAILED "+e);}
            },h);
            input=reader.getSurface();
            note("CAPTURE_ONLY: acquireLatestImage may skip images; different consumer and timestamp semantics, not exact capture latency.");
        }else configureEncoder();
    }
    private void configureEncoder() throws Exception {
        codec=SourceProbeCodec.create(profile,width,height,effectiveRate(),effectiveCap(),new MediaCodec.Callback(){
            @Override public void onInputBufferAvailable(MediaCodec c,int i){if(!done&&c==codec)finish("FAILED unexpected Surface input callback");}
            @Override public void onOutputBufferAvailable(MediaCodec c,int i,MediaCodec.BufferInfo b){
                if(done||c!=codec)return;try{observe(c,i,b);}catch(Exception e){finish("FAILED callback "+e);}
            }
            @Override public void onOutputFormatChanged(MediaCodec c,MediaFormat f){if(!done&&c==codec)note("OUTPUT "+f);}
            @Override public void onError(MediaCodec c,MediaCodec.CodecException e){
                if(done||c!=codec)return;
                if(!vbvTest){finish("FAILED codec "+e);return;}
                // Vendor rejection can arrive after start. Save partial data and
                // let the normal stage tick move on without changing the controls.
                start=0;skipped=true;failed++;
                note("FAILED_CODEC profile="+stageLabel()+" "+e);
                try{display.setSurface(null);releaseConsumer();writeTrace(false);}
                catch(Exception cleanup){finish("FAILED cleanup "+cleanup);}
            }
        },h,this::note,vbvTest?EncoderSweepPlan.at(stage):null);
        input=codec.createInputSurface();codec.start();codecStarted=true;
        if(vbvTest&&Build.VERSION.SDK_INT>=33){
            qpStatsAvailable=codec.getCodecInfo().getCapabilitiesForType(profile.mime()).isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_EncodingStatistics);
        }
        MediaFormat inputFormat=codec.getInputFormat();
        note("INPUT "+inputFormat);
        if(vbvTest){
            String key=EncoderSweepPlan.at(stage).key;
            if(key!=null)note("QP_ECHO key="+key+" inputValue="+inputFormat.getInteger(key,-1)+" missing=-1");
        }
    }
    private void observe(MediaCodec c,int i,MediaCodec.BufferInfo b){
        long now=System.nanoTime()/1000;
        try{
            if(start>0&&b.size>0&&(b.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                if((b.flags&MediaCodec.BUFFER_FLAG_PARTIAL_FRAME)!=0){window.partial();if(vbvTest)throw new IllegalStateException("Partial AU: cannot compare complete frame sizes");}
                else {
                    boolean key=(b.flags&MediaCodec.BUFFER_FLAG_KEY_FRAME)!=0;
                    window.observe(now,b.presentationTimeUs,b.size,key);
                    if(vbvTest){
                        int qp=-1,picture=0;
                        if(qpStatsAvailable&&!qpStatsFailed){
                            try{
                                MediaFormat perFrame=c.getOutputFormat(i);
                                qp=perFrame.getInteger(MediaFormat.KEY_VIDEO_QP_AVERAGE,-1);
                                picture=perFrame.getInteger(MediaFormat.KEY_PICTURE_TYPE,0);
                            }catch(RuntimeException e){qpStatsFailed=true;note("QP_STATS_READ_FAILED "+e);}
                        }
                        window.observeEncodingStats(qp,picture,b.size,key);
                        trace.add(b.presentationTimeUs,now,b.size,qp,picture,key);
                    }
                    if(!firstOutputLogged){firstOutputLogged=true;note("FIRST_OUTPUT elapsedMs="+(SystemClock.elapsedRealtime()-start)+" key="+key);}
                    if(key&&syncRequestedUs>0&&nextKeyAfterRequestUs<0&&b.presentationTimeUs>=syncRequestedUs){
                        nextKeyAfterRequestUs=now-syncRequestedUs;
                        note("REQUEST_KEY_OBSERVED afterUs="+nextKeyAfterRequestUs+" ptsAgeUs="+(now-b.presentationTimeUs)+" size="+b.size+"; flag only, causality unverified");
                    }
                }
            }
        }finally{c.releaseOutputBuffer(i,false);}
    }
    private final MediaCodec.BufferInfo pollInfo=new MediaCodec.BufferInfo();
    private final Runnable poll=new Runnable(){@Override public void run(){
        if(done||codec==null||profile!=SourceProbeProfile.SYNC)return;
        try{int i=codec.dequeueOutputBuffer(pollInfo,5000);
            if(i>=0)observe(codec,i,pollInfo);else if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED)note("OUTPUT "+codec.getOutputFormat());
            h.post(this);
        }catch(Exception e){finish("FAILED poll "+e);}
    }};
    private final Runnable tick=new Runnable(){@Override public void run(){
        if(done)return;
        try{
            long now=SystemClock.elapsedRealtime();Display d=getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            float hz=d==null?-1:d.getRefreshRate();int thermal=getSystemService(PowerManager.class).getCurrentThermalStatus();
            if(SourceGameClock.failure!=null){finish("FAILED 3D "+SourceGameClock.failure);return;}
            if(thermal>=PowerManager.THERMAL_STATUS_SEVERE){finish("THERMAL_STOP status="+thermal);return;}
            if(!SourceProbeProfile.matchesHz(hz)){finish("HZ_STOP actualHz="+hz+"; установите 60 Гц вручную");return;}
            autoTick(now,hz,thermal);
        }catch(Exception e){finish("FAILED metrics "+e);}
    }};
    private int batteryTemp(){
        Intent battery=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        return battery==null?Integer.MIN_VALUE:battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Integer.MIN_VALUE);
    }
    private void noteStage(){
        firstOutputLogged=false;syncAttempted=false;syncRequestedUs=-1;nextKeyAfterRequestUs=-1;
        int batteryTemp=batteryTemp();
        int requested=SourceProbeProfile.DISPLAY_HZ;
        modeMatchedWindows=modeMismatchedWindows=0;minHz=Float.POSITIVE_INFINITY;maxHz=Float.NEGATIVE_INFINITY;
        note("STAGE_BEGIN index="+(stage+1)+"/"+stageCount()+" profile="+stageLabel()+" requestedHz="+requested+" size="+width+"x"+height+" targetFps="+stageFps()+" cap="+effectiveCap()+" rate="+effectiveRate()+" bitrate="+stageBitrate()+" batteryTempDeciC="+batteryTemp+" suiteMs="+(SystemClock.elapsedRealtime()-suiteStart));
    }
    private void autoTick(long now,float hz,int thermal) throws Exception {
        long end=stageOrigin+slotSeconds()*1000L;
        long warm=stageOrigin+SourceProbeProfile.WARMUP_SECONDS*1000L;
        status="Этап "+(stage+1)+"/"+stageCount()+" · "+stageLabel();
        Intent battery=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int temp=battery==null?Integer.MIN_VALUE:battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Integer.MIN_VALUE);
        int level=battery==null?-1:battery.getIntExtra(BatteryManager.EXTRA_LEVEL,-1),scale=battery==null?-1:battery.getIntExtra(BatteryManager.EXTRA_SCALE,-1);
        int percent=level>=0&&scale>0?100*level/scale:-1;
        int plugged=battery==null?-1:battery.getIntExtra(BatteryManager.EXTRA_PLUGGED,-1);
        if(temp>=450){finish("THERMAL_STOP batteryTempDeciC="+temp);return;}
        if(percent>=0&&percent<=15){finish("BATTERY_STOP percent="+percent);return;}
        String state=skipped?"Пропущен":measuring?"Измерение":"Прогрев";
        int requestedHz=SourceProbeProfile.DISPLAY_HZ;
        boolean hzMatch=SourceProbeProfile.matchesHz(hz);
        String target=stageFps()==0?"capture":Integer.toString(stageFps())+" FPS";
        String environment=String.format(java.util.Locale.ROOT,"%s | %dx%d @ %s | экран %.0f / %d Hz %s\nБатарея %s | thermal %d",state,width,height,target,hz,requestedHz,hzMatch?"OK":"≠",temp==Integer.MIN_VALUE?"—":String.format(java.util.Locale.ROOT,"%.1f °C",temp/10.0),thermal);
        if(!measuring||skipped)hud=environment;
        if(vbvTest&&!skipped&&!measuring&&now>=warm&&!firstOutputLogged){
            start=0;skipped=true;failed++;
            note("NO_OUTPUT profile="+stageLabel());
            display.setSurface(null);releaseConsumer();writeTrace(false);
        }
        if(!skipped&&!measuring&&now>=warm){
            if(now>=end)throw new IllegalStateException("Stage missed measurement window");
            if(!SourceGameClock.hasFrames())throw new IllegalStateException("No 3D frames during warmup");
            note("SCENE_VIEWPORT "+SourceGameClock.viewport+" renderer="+SourceGameClock.renderer);
            note("WARMUP_END suiteMs="+(now-suiteStart)+" "+window.snapshot(System.nanoTime()/1000,now-last)+" "+SourceGameClock.drain(now-last));
            if(vbvTest)note("WARMUP_SUMMARY "+window.summary());
            window=new SourceProbeWindow(stageFps());last=now;lastCpuMs=android.os.Process.getElapsedCpuTime();measuring=true;
            note("MEASURE_BEGIN profile="+stageLabel()+" requestedHz="+requestedHz+" actualHz="+hz+" modeRequest=MANUAL"+" hzMatch="+hzMatch+" suiteMs="+(now-suiteStart));
        }else if(!skipped&&measuring&&now>last){
            if(profile==SourceProbeProfile.REQUEST_SYNC&&!syncAttempted&&now>=warm+15000){
                syncAttempted=true;syncRequestedUs=System.nanoTime()/1000;
                try{Bundle params=new Bundle();params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0);codec.setParameters(params);note("REQUEST_KEY sentUs="+syncRequestedUs);}
                catch(RuntimeException e){syncRequestedUs=-1;note("REQUEST_KEY_FAILED "+e);}
            }
            if(hzMatch)modeMatchedWindows++;else modeMismatchedWindows++;
            minHz=Math.min(minHz,hz);maxHz=Math.max(maxHz,hz);
            long cpu=android.os.Process.getElapsedCpuTime();
            double cpuPct=100.0*(cpu-lastCpuMs)/(now-last);
            String capture=window.snapshot(System.nanoTime()/1000,now-last),scene=SourceGameClock.drain(now-last);
            int draws=SourceGameClock.drawCalls,tris=SourceGameClock.triangles;
            note("tMs="+(now-start)+" suiteMs="+(now-suiteStart)+" physicalHz="+hz+" requestedHz="+requestedHz+" hzMatch="+hzMatch+" modeRequest=MANUAL"+" thermal="+thermal+" batteryTempDeciC="+temp+" batteryPct="+percent+" plugged="+plugged+
                " cpuOneCorePct="+cpuPct+" javaHeapBytes="+(Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())+" nativeHeapAllocatedBytes="+Debug.getNativeHeapAllocatedSize()+" "+capture+" "+scene+" sceneDrawCalls="+draws+" sceneTriangles="+tris);
            String age95=window.lastP95Us<0?"—":String.format(java.util.Locale.ROOT,"%.1f",window.lastP95Us/1000.0);
            String age99=window.lastP99Us<0?"—":String.format(java.util.Locale.ROOT,"%.1f",window.lastP99Us/1000.0);
            hud=environment+String.format(java.util.Locale.ROOT,"\n3D submit %.1f FPS | пауза %.1f ms | %,d tri\n%s %.1f FPS | %.2f Mbps | gap %.1f ms\nВозраст P95/P99 %s/%s ms | CPU %.0f%% ядра",SourceGameClock.lastFps,SourceGameClock.lastGapUs/1000.0,tris,profile==SourceProbeProfile.CAPTURE_ONLY?"Захват":"Кодер",window.lastFps,window.lastMbps,window.lastGapUs/1000.0,age95,age99,cpuPct);
            lastCpuMs=cpu;
            last=now;
        }
        if(skipped||now>=end){
            if(skipped)note("STAGE_SKIPPED index="+(stage+1)+" profile="+stageLabel());
            else {completed++;if(profile==SourceProbeProfile.REQUEST_SYNC)note("REQUEST_KEY_RESULT requestedUs="+syncRequestedUs+" nextFlagAfterUs="+nextKeyAfterRequestUs);note("STAGE_END index="+(stage+1)+" profile="+stageLabel()+" requestedHz="+requestedHz+" hzMatchedWindows="+modeMatchedWindows+" hzMismatchedWindows="+modeMismatchedWindows+" minHz="+minHz+" maxHz="+maxHz+" requestedModeVerified="+(modeMatchedWindows>0&&modeMismatchedWindows==0)+" "+window.summary());}
            // Serialize the bounded trace only after the stage stops, never in the callback.
            if(vbvTest&&!skipped){
                start=0;
                display.setSurface(null);
                releaseConsumer();
                writeTrace(true);
            }
            if(!vbvTest&&!skipped)recordCandidate();
            if(out==null||out.checkError())throw new IOException("Report write failed");
            if(!vbvTest&&!checkpoint.edit().putInt("next",stage+1).putInt("completed",completed).putInt("unsupported",unsupported).putInt("failed",failed)
                .putInt("cap",bestCap).putInt("rate",bestRate).putLong("capScore",bestCapScore).putLong("rateScore",bestRateScore).commit())
                throw new IOException("Checkpoint write failed");
            if(!vbvTest)note("CHECKPOINT nextIndex="+(stage+2)+" bestCap="+bestCap+" bestRate="+bestRate);
            start=0;
            if(++stage==stageCount()){finish("COMPLETE "+(vbvTest?"p-min24-32":"qualcomm60extreme")+" completed="+completed+" unsupported="+unsupported+" failed="+failed);return;}
            if(!vbvTest){display.setSurface(null);releaseConsumer();}
            startStage();
        }
        long next=stageOrigin+((measuring||skipped)?slotSeconds():SourceProbeProfile.WARMUP_SECONDS)*1000L;
        h.postDelayed(tick,Math.max(1,Math.min(1000,next-SystemClock.elapsedRealtime())));
    }
    private int effectiveCap(){return vbvTest?EncoderSweepPlan.at(stage).cap:profile.combo()?bestCap:profile.maxFps();}
    private int effectiveRate(){return vbvTest?EncoderSweepPlan.at(stage).rate:profile.combo()?bestRate:profile.requestedRate();}
    private void recordCandidate(){
        if(!profile.capCandidate()&&!profile.rateCandidate())return;
        long score=window.candidateScore();
        if(profile.capCandidate()&&score<bestCapScore){bestCapScore=score;bestCap=effectiveCap();}
        if(profile.rateCandidate()&&score<bestRateScore){bestRateScore=score;bestRate=effectiveRate();}
        note("CANDIDATE index="+(stage+1)+" eligible="+(score!=Long.MAX_VALUE)+" score="+score+" bestCap="+bestCap+" bestRate="+bestRate+"; single-factor screening, not production decision");
    }
    private void startStage() throws Exception {
        measuring=false;skipped=false;start=0;
        trace=null;scene=null;qpStatsAvailable=qpStatsFailed=false;
        profile=stageProfile();window=new SourceProbeWindow(stageFps());
        status="Этап "+(stage+1)+"/"+stageCount()+" · "+stageLabel();hud="Прогрев";
        int nextWidth=stageWidth(),nextHeight=stageHeight();
        if(width!=nextWidth||height!=nextHeight){width=nextWidth;height=nextHeight;display.resize(width,height,dpi);}
        noteStage();
        if(profile.combo())note("FINALIST cap="+bestCap+" rate="+bestRate+" capEligible="+(bestCapScore!=Long.MAX_VALUE)+" rateEligible="+(bestRateScore!=Long.MAX_VALUE)+"; provisional, compare repeated reference");
        try{
            prepareConsumer();
            if(vbvTest)trace=new EncoderSweepPlan.Trace();
            stageOrigin=start=last=SystemClock.elapsedRealtime();
            beginScene();
            if(vbvTest)scene=EncoderSweepPlan.begin(System.nanoTime()/1000);
            display.setSurface(input);
            if(vbvTest)note("SCENE_BEGIN originUs="+scene.originUs+" profile="+stageLabel());
            note("ATTACHED suiteMs="+(stageOrigin-suiteStart)+" virtualHz="+display.getDisplay().getRefreshRate());
            if(profile==SourceProbeProfile.SYNC)h.post(poll);
        }catch(SourceProbeCodec.UnsupportedProfile e){
            if(!vbvTest&&(profile==SourceProbeProfile.REFERENCE||profile==SourceProbeProfile.CHECK_REF))throw e;
            display.setSurface(null);releaseConsumer();skipped=true;start=0;unsupported++;note("UNSUPPORTED profile="+stageLabel()+" "+e.getMessage());
            stageOrigin=SystemClock.elapsedRealtime();beginScene();
        }catch(IllegalArgumentException|MediaCodec.CodecException e){
            if(!vbvTest&&(profile==SourceProbeProfile.REFERENCE||profile==SourceProbeProfile.CHECK_REF))throw e;
            display.setSurface(null);releaseConsumer();skipped=true;start=0;failed++;note("FAILED_START profile="+stageLabel()+" "+e);
            stageOrigin=SystemClock.elapsedRealtime();beginScene();
        }
    }
    private void releaseConsumer(){
        if(h!=null)h.removeCallbacks(poll);
        MediaCodec previous=codec;codec=null;
        boolean started=codecStarted;codecStarted=false;
        try{
            if(previous!=null){try{if(started)previous.stop();}finally{previous.release();}}
        }finally{
            if(reader!=null){try{reader.close();}finally{reader=null;input=null;}}
            else if(input!=null){input.release();input=null;}
        }
    }
    private void writeTrace(boolean finished){
        if(trace==null||scene==null||out==null)return;
        EncoderSweepPlan.end();
        note("BURST_TRACE stage="+(stage+1)+" originUs="+scene.originUs+" statsAdvertised="+qpStatsAvailable+" statsReadFailed="+qpStatsFailed);
        note(trace.report(scene,EncoderSweepPlan.at(stage),stage+1,finished,out));
        trace=null;scene=null;
    }
    private void note(String s){android.util.Log.i("SourceProbe",s);if(out!=null){out.println(s);out.flush();}}
    private void finish(String reason){
        if(done)return;done=true;
        if(h!=null)h.removeCallbacksAndMessages(null);
        if(start>0){long now=SystemClock.elapsedRealtime();if(now>last)note((!measuring?"FINAL_WARMUP":"FINAL")+" tMs="+(now-start)+" "+window.snapshot(System.nanoTime()/1000,now-last)+" "+SourceGameClock.drain(now-last));
            note("STAGE_INCOMPLETE index="+(stage+1)+" profile="+stageLabel()+" measuring="+measuring+" "+window.summary());}
        if(vbvTest){writeTrace(false);EncoderSweepPlan.end();}
        note("END "+reason);
        if(out!=null&&out.checkError())reason="Ошибка записи отчёта";
        if(display!=null){try{display.release();}catch(Exception ignored){}display=null;}
        if(projection!=null){try{projection.unregisterCallback(projectionCallback);projection.stop();}catch(Exception ignored){}projection=null;}
        try{releaseConsumer();}catch(Exception e){android.util.Log.w("SourceProbe","consumer cleanup",e);}
        if(out!=null){out.close();out=null;}
        status=reason;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();if(thread!=null)thread.quitSafely();running=false;
    }
    @Override public void onDestroy(){if(h!=null)h.post(()->finish("service destroyed"));super.onDestroy();}
}
