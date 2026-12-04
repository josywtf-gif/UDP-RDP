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
import java.util.Arrays;

/** Opt-in, bounded foreground test. No network, decoder, audio or saved pixels. */
public final class SourceProbeService extends Service {
    static final String STOP="com.udprdp.codecprobe.STOP_SOURCE";
    static volatile boolean running;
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
        profile=SourceProbeProfile.autoStage(0);window=new SourceProbeWindow(profile.fps());
        if(permission==null){stopSelf();return START_NOT_STICKY;}
        try{
            NotificationManager nm=getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("source-probe","Source probe",NotificationManager.IMPORTANCE_LOW));
            PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,SourceProbeService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            PendingIntent open=PendingIntent.getActivity(this,2,new Intent(this,ProbeActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            Notification n=new Notification.Builder(this,"source-probe").setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("UDP-RDP: тест задержки").setContentText("EXTREME, только 60 Гц. Не сворачивайте приложение.")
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
            profile=SourceProbeProfile.autoStage(stage);
            out=new PrintWriter(new BufferedWriter(new FileWriter(report,true)));
            width=profile.width();height=profile.height();
            dpi=getResources().getDisplayMetrics().densityDpi;
            suiteStart=SystemClock.elapsedRealtime();
            note("W05-DIAG-010 "+Build.MANUFACTURER+" "+Build.MODEL+" API "+Build.VERSION.SDK_INT+" profile=qualcomm60-extreme duration="+DURATION+" size="+width+"x"+height+" dpi="+dpi);
            note("SESSION_BEGIN epoch="+System.currentTimeMillis()+" resumeIndex="+(stage+1)+" report="+reportName+" bestCap="+bestCap+" bestRate="+bestRate);
            note("DEVICE build="+Build.FINGERPRINT+" hardware="+Build.HARDWARE+" soc="+(Build.VERSION.SDK_INT>=31?Build.SOC_MODEL:"unknown"));
            note("THERMAL_POLICY no cooling slots; stop at severe or higher, reported battery >=45 C or charge <=15%; restart unfinished stage");
            Display initial=getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            if(initial==null||!SourceProbeProfile.matchesHz(initial.getRefreshRate())){finish("HZ_STOP: установите 60 Гц вручную");return;}
            note("PTS age assumes nanoTime clock as in sender; includes capture/encode/callback. No saved pixels or source recovery. Canvas fixed within each stage; use landscape.");
            projection=getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK,permission);
            if(projection==null)throw new IllegalStateException("MediaProjection unavailable");
            projection.registerCallback(projectionCallback,h);
            note("AUTO_PLAN stages="+SourceProbeProfile.AUTO_COUNT+" slotSeconds="+SourceProbeProfile.SLOT_SECONDS+" warmupSeconds="+SourceProbeProfile.WARMUP_SECONDS+"; manual physical 60 Hz only; control after three variants; final repeat CAP/rate candidates; one projection/display per session");
            note("DISPLAY_POLICY manual 60 Hz only; never change settings; abort current stage on any sampled mismatch; resume with fresh capture consent");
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
            startStage();
            h.postDelayed(tick,1000);
        }catch(Exception e){finish("FAILED "+e);}
    }
    private static final class UnsupportedProfile extends Exception {
        UnsupportedProfile(String reason){super(reason);}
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
        String mime=profile.mime();
        MediaCodecInfo selected=null;
        for(MediaCodecInfo info:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
            if(!info.isEncoder()||!info.isHardwareAccelerated()||info.isSoftwareOnly()||!Arrays.asList(info.getSupportedTypes()).contains(mime))continue;
            try{
                MediaCodecInfo.CodecCapabilities c=info.getCapabilitiesForType(mime);
                if(!c.getVideoCapabilities().areSizeAndRateSupported(width,height,profile.fps())||!Arrays.stream(c.colorFormats).anyMatch(x->x==MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface))continue;
                if(info.getCanonicalName().equals(mime.equals("video/avc")?"c2.qti.avc.encoder":"c2.qti.hevc.encoder")&&selected==null)selected=info;
            }catch(RuntimeException e){note("CAP_FAILED "+info.getName()+" "+e);}
        }
        if(selected==null)throw new UnsupportedProfile("No matching Qualcomm c2.qti hardware "+mime+" Surface encoder");
        MediaCodecInfo.CodecCapabilities caps=selected.getCapabilitiesForType(mime);
        int rate=effectiveRate();
        if(rate>profile.fps()&&!caps.getVideoCapabilities().areSizeAndRateSupported(width,height,rate)){
            throw new UnsupportedProfile("Exact operating rate "+rate+" not advertised; no silent substitution");
        }
        int bitrateMode=profile==SourceProbeProfile.VBR?MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR:MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR;
        if(!caps.getVideoCapabilities().getBitrateRange().contains(profile.bitrate()))throw new UnsupportedProfile("Requested bitrate unavailable");
        note("CAPABILITY canonical="+selected.getCanonicalName()+" name="+selected.getName()+" bitrateRange="+caps.getVideoCapabilities().getBitrateRange()+" qpBounds="+(Build.VERSION.SDK_INT>=31&&caps.isFeatureSupported("qp-bounds")));
        if(!caps.getEncoderCapabilities().isBitrateModeSupported(bitrateMode))throw new UnsupportedProfile("Requested bitrate mode unavailable; no silent fallback");
        MediaFormat f=MediaFormat.createVideoFormat(mime,width,height);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE,profile.bitrate());f.setInteger(MediaFormat.KEY_BITRATE_MODE,bitrateMode);
        f.setInteger(MediaFormat.KEY_FRAME_RATE,profile.fps());
        if(rate>0)f.setInteger(MediaFormat.KEY_OPERATING_RATE,rate);
        int cap=effectiveCap();
        if(cap>0)f.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER,(float)cap);
        f.setFloat(MediaFormat.KEY_I_FRAME_INTERVAL,profile.idrSeconds());
        if(profile!=SourceProbeProfile.NO_LATENCY)f.setInteger(MediaFormat.KEY_LATENCY,0);
        // Keep live baseline hint for comparison; Android documents it for decoders.
        if(Build.VERSION.SDK_INT>=30&&profile!=SourceProbeProfile.NO_STD_LL)f.setInteger(MediaFormat.KEY_LOW_LATENCY,1);
        f.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);
        if(profile!=SourceProbeProfile.NO_PRIORITY)f.setInteger(MediaFormat.KEY_PRIORITY,0);
        if(profile==SourceProbeProfile.QP24){
            if(Build.VERSION.SDK_INT<31||!caps.isFeatureSupported("qp-bounds"))throw new UnsupportedProfile("qp-bounds unavailable");
            f.setInteger(MediaFormat.KEY_VIDEO_QP_I_MIN,24);
        }
        codec=MediaCodec.createByCodecName(selected.getName());
        String vendor="vendor.qti-ext-enc-low-latency.enable";
        boolean vendorAvailable=false;
        if(Build.VERSION.SDK_INT>=31&&codec.getSupportedVendorParameters().contains(vendor)){
            MediaCodec.ParameterDescriptor d=codec.getParameterDescriptor(vendor);
            vendorAvailable=d!=null&&d.getType()==MediaFormat.TYPE_INTEGER;
        }
        if(!vendorAvailable)throw new UnsupportedProfile("Qualcomm integer low-latency hint unavailable; no comparable control");
        boolean vendorEnabled=profile!=SourceProbeProfile.NO_VENDOR;
        boolean async=profile!=SourceProbeProfile.SYNC;
        note("VENDOR_HINT available="+vendorAvailable+" enabled="+vendorEnabled);
        if(vendorEnabled)f.setInteger(vendor,1);
        note("ENC "+codec.getName()+" canonical="+codec.getCanonicalName()+" async="+async+" requested="+f);
        if(async)codec.setCallback(new MediaCodec.Callback(){
            @Override public void onInputBufferAvailable(MediaCodec c,int i){if(!done&&c==codec)finish("FAILED unexpected Surface input callback");}
            @Override public void onOutputBufferAvailable(MediaCodec c,int i,MediaCodec.BufferInfo b){
                if(done||c!=codec)return;try{observe(c,i,b);}catch(Exception e){finish("FAILED callback "+e);}
            }
            @Override public void onOutputFormatChanged(MediaCodec c,MediaFormat f){if(!done&&c==codec)note("OUTPUT "+f);}
            @Override public void onError(MediaCodec c,MediaCodec.CodecException e){if(!done&&c==codec)finish("FAILED codec "+e);}
        },h);
        codec.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);input=codec.createInputSurface();codec.start();codecStarted=true;
        note("INPUT "+codec.getInputFormat());
    }
    private void observe(MediaCodec c,int i,MediaCodec.BufferInfo b){
        long now=System.nanoTime()/1000;
        try{
            if(start>0&&b.size>0&&(b.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                if((b.flags&MediaCodec.BUFFER_FLAG_PARTIAL_FRAME)!=0)window.partial();
                else {
                    boolean key=(b.flags&MediaCodec.BUFFER_FLAG_KEY_FRAME)!=0;
                    window.observe(now,b.presentationTimeUs,b.size,key);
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
        note("STAGE_BEGIN index="+(stage+1)+"/"+SourceProbeProfile.AUTO_COUNT+" profile="+profile.id+" requestedHz="+requested+" size="+width+"x"+height+" targetFps="+profile.fps()+" cap="+effectiveCap()+" rate="+effectiveRate()+" bitrate="+profile.bitrate()+" batteryTempDeciC="+batteryTemp+" suiteMs="+(SystemClock.elapsedRealtime()-suiteStart));
    }
    private void autoTick(long now,float hz,int thermal) throws Exception {
        long end=stageOrigin+SourceProbeProfile.durationSeconds(stage)*1000L;
        long warm=stageOrigin+SourceProbeProfile.WARMUP_SECONDS*1000L;
        status="Этап "+(stage+1)+"/"+SourceProbeProfile.AUTO_COUNT+" · "+profile.id;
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
        String target=profile.fps()==0?"capture":Integer.toString(profile.fps())+" FPS";
        String environment=String.format(java.util.Locale.ROOT,"%s | %dx%d @ %s | экран %.0f / %d Hz %s\nБатарея %s | thermal %d",state,width,height,target,hz,requestedHz,hzMatch?"OK":"≠",temp==Integer.MIN_VALUE?"—":String.format(java.util.Locale.ROOT,"%.1f °C",temp/10.0),thermal);
        if(!measuring||skipped)hud=environment;
        if(!skipped&&!measuring&&now>=warm){
            if(now>=end)throw new IllegalStateException("Stage missed measurement window");
            if(!SourceGameClock.hasFrames())throw new IllegalStateException("No 3D frames during warmup");
            note("SCENE_VIEWPORT "+SourceGameClock.viewport+" renderer="+SourceGameClock.renderer);
            note("WARMUP_END suiteMs="+(now-suiteStart)+" "+window.snapshot(System.nanoTime()/1000,now-last)+" "+SourceGameClock.drain(now-last));
            window=new SourceProbeWindow(profile.fps());last=now;lastCpuMs=android.os.Process.getElapsedCpuTime();measuring=true;
            note("MEASURE_BEGIN profile="+profile.id+" requestedHz="+requestedHz+" actualHz="+hz+" modeRequest=MANUAL"+" hzMatch="+hzMatch+" suiteMs="+(now-suiteStart));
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
            if(skipped)note("STAGE_SKIPPED index="+(stage+1)+" profile="+profile.id);
            else {completed++;if(profile==SourceProbeProfile.REQUEST_SYNC)note("REQUEST_KEY_RESULT requestedUs="+syncRequestedUs+" nextFlagAfterUs="+nextKeyAfterRequestUs);note("STAGE_END index="+(stage+1)+" profile="+profile.id+" requestedHz="+requestedHz+" hzMatchedWindows="+modeMatchedWindows+" hzMismatchedWindows="+modeMismatchedWindows+" minHz="+minHz+" maxHz="+maxHz+" requestedModeVerified="+(modeMatchedWindows>0&&modeMismatchedWindows==0)+" "+window.summary());}
            if(!skipped)recordCandidate();
            if(out==null||out.checkError())throw new IOException("Report write failed");
            if(!checkpoint.edit().putInt("next",stage+1).putInt("completed",completed).putInt("unsupported",unsupported).putInt("failed",failed)
                .putInt("cap",bestCap).putInt("rate",bestRate).putLong("capScore",bestCapScore).putLong("rateScore",bestRateScore).commit())
                throw new IOException("Checkpoint write failed");
            note("CHECKPOINT nextIndex="+(stage+2)+" bestCap="+bestCap+" bestRate="+bestRate);
            start=0;
            if(++stage==SourceProbeProfile.AUTO_COUNT){finish("COMPLETE qualcomm60extreme completed="+completed+" unsupported="+unsupported+" failed="+failed);return;}
            display.setSurface(null);releaseConsumer();startStage();
        }
        long next=stageOrigin+((measuring||skipped)?SourceProbeProfile.durationSeconds(stage):SourceProbeProfile.WARMUP_SECONDS)*1000L;
        h.postDelayed(tick,Math.max(1,Math.min(1000,next-SystemClock.elapsedRealtime())));
    }
    private int effectiveCap(){return profile.combo()?bestCap:profile.maxFps();}
    private int effectiveRate(){return profile.combo()?bestRate:profile.requestedRate();}
    private void recordCandidate(){
        if(!profile.capCandidate()&&!profile.rateCandidate())return;
        long score=window.candidateScore();
        if(profile.capCandidate()&&score<bestCapScore){bestCapScore=score;bestCap=effectiveCap();}
        if(profile.rateCandidate()&&score<bestRateScore){bestRateScore=score;bestRate=effectiveRate();}
        note("CANDIDATE index="+(stage+1)+" eligible="+(score!=Long.MAX_VALUE)+" score="+score+" bestCap="+bestCap+" bestRate="+bestRate+"; single-factor screening, not production decision");
    }
    private void startStage() throws Exception {
        measuring=false;skipped=false;start=0;
        profile=SourceProbeProfile.autoStage(stage);window=new SourceProbeWindow(profile.fps());
        status="Этап "+(stage+1)+"/"+SourceProbeProfile.AUTO_COUNT+" · "+profile.id;hud="Прогрев";
        int nextWidth=profile.width(),nextHeight=profile.height();
        if(width!=nextWidth||height!=nextHeight){width=nextWidth;height=nextHeight;display.resize(width,height,dpi);}
        noteStage();
        if(profile.combo())note("FINALIST cap="+bestCap+" rate="+bestRate+" capEligible="+(bestCapScore!=Long.MAX_VALUE)+" rateEligible="+(bestRateScore!=Long.MAX_VALUE)+"; provisional, compare repeated reference");
        try{
            prepareConsumer();
            stageOrigin=start=last=SystemClock.elapsedRealtime();
            SourceGameClock.begin(stageOrigin,stage);
            display.setSurface(input);
            note("ATTACHED suiteMs="+(stageOrigin-suiteStart)+" virtualHz="+display.getDisplay().getRefreshRate());
            if(profile==SourceProbeProfile.SYNC)h.post(poll);
        }catch(UnsupportedProfile e){
            if(profile==SourceProbeProfile.REFERENCE||profile==SourceProbeProfile.CHECK_REF)throw e;
            display.setSurface(null);releaseConsumer();skipped=true;start=0;unsupported++;note("UNSUPPORTED profile="+profile.id+" "+e.getMessage());
            stageOrigin=SystemClock.elapsedRealtime();SourceGameClock.begin(stageOrigin,stage);
        }catch(IllegalArgumentException|MediaCodec.CodecException e){
            if(profile==SourceProbeProfile.REFERENCE||profile==SourceProbeProfile.CHECK_REF)throw e;
            display.setSurface(null);releaseConsumer();skipped=true;start=0;failed++;note("FAILED_START profile="+profile.id+" "+e);
            stageOrigin=SystemClock.elapsedRealtime();SourceGameClock.begin(stageOrigin,stage);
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
    private void note(String s){android.util.Log.i("SourceProbe",s);if(out!=null){out.println(s);out.flush();}}
    private void finish(String reason){
        if(done)return;done=true;
        if(h!=null)h.removeCallbacksAndMessages(null);
        if(start>0){long now=SystemClock.elapsedRealtime();if(now>last)note((!measuring?"FINAL_WARMUP":"FINAL")+" tMs="+(now-start)+" "+window.snapshot(System.nanoTime()/1000,now-last)+" "+SourceGameClock.drain(now-last));
            note("STAGE_INCOMPLETE index="+(stage+1)+" profile="+profile.id+" measuring="+measuring+" "+window.summary());}
        note("END "+reason);
        if(display!=null){try{display.release();}catch(Exception ignored){}display=null;}
        if(projection!=null){try{projection.unregisterCallback(projectionCallback);projection.stop();}catch(Exception ignored){}projection=null;}
        try{releaseConsumer();}catch(Exception e){android.util.Log.w("SourceProbe","consumer cleanup",e);}
        if(out!=null){out.close();out=null;}
        status=reason;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();if(thread!=null)thread.quitSafely();running=false;
    }
    @Override public void onDestroy(){if(h!=null)h.post(()->finish("service destroyed"));super.onDestroy();}
}
