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
    private long suiteStart;
    private long start,last;
    private SourceProbeProfile profile;
    private static final int DURATION=SourceProbeProfile.AUTO_SECONDS;
    private int width,height;
    private boolean done,codecStarted;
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
                .setContentTitle("UDP-RDP: тест задержки").setContentText("3D-стресс-тест 30 минут. Не сворачивайте приложение.")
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
            out=new PrintWriter(new BufferedWriter(new FileWriter(new File(dir,"source-game30-matrix-"+System.currentTimeMillis()+".txt"))));
            width=profile.width();height=profile.height();
            dpi=getResources().getDisplayMetrics().densityDpi;
            note("W05-DIAG-008 "+Build.MANUFACTURER+" "+Build.MODEL+" API "+Build.VERSION.SDK_INT+" profile=game30 duration="+DURATION+" size="+width+"x"+height+" dpi="+dpi);
            note("PTS age assumes nanoTime clock as in sender; includes capture/encode/callback. No saved pixels or source recovery. Canvas fixed within each stage; use landscape.");
            projection=getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK,permission);
            if(projection==null)throw new IllegalStateException("MediaProjection unavailable");
            projection.registerCallback(projectionCallback,h);
            note("AUTO_PLAN stages="+SourceProbeProfile.AUTO_COUNT+" slotSeconds="+SourceProbeProfile.SLOT_SECONDS+" warmupSeconds="+SourceProbeProfile.WARMUP_SECONDS+"; three requested Hz blocks, two baselines per block, one projection/display, sequential consumers");
            note("DISPLAY_POLICY preferredDisplayModeId same resolution, requested not guaranteed; actual Hz and mode match recorded per window; fallback samples are not evidence for requested Hz");
            Display physical=getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            if(physical!=null)for(Display.Mode m:physical.getSupportedModes())note("DISPLAY_MODE id="+m.getModeId()+" size="+m.getPhysicalWidth()+"x"+m.getPhysicalHeight()+" hz="+m.getRefreshRate());
            note("CADENCE bins=interval/targetPeriod:<0.75/0.75..1.25/>1.25..1.5/>1.5; target=0 capture only; fpsOutsideTarget1 uses abs(fps-target)>1, dt>=500ms");
            prepareConsumer();
            display=projection.createVirtualDisplay("UDP-RDP source probe",width,height,dpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,null,new VirtualDisplay.Callback(){
                @Override public void onPaused(){note("VD_PAUSED");}
                @Override public void onResumed(){note("VD_RESUMED");}
                @Override public void onStopped(){note("VD_STOPPED");}
            },h);
            if(display==null)throw new IllegalStateException("VirtualDisplay unavailable");
            start=last=SystemClock.elapsedRealtime();
            suiteStart=start;SourceGameClock.begin(start);note("WORKLOAD game3d-v2-heavy GLES2 repeat60s native viewport; 56 vehicles, detailed geometry, 1024 texture, six dynamic lights, blended particles; submitted frames, not physical presentation; cpuOneCorePct includes renderer; GPU utilization not measured");noteStage();
            display.setSurface(input);
            note("ATTACHED virtualHz="+display.getDisplay().getRefreshRate()+" attachElapsedMs="+(SystemClock.elapsedRealtime()-start));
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
                if(selected==null||info.getName().equals(mime.equals("video/avc")?"c2.qti.avc.encoder":"c2.qti.hevc.encoder"))selected=info;
            }catch(RuntimeException e){note("CAP_FAILED "+info.getName()+" "+e);}
        }
        if(selected==null)throw new UnsupportedProfile("No exact hardware "+mime+" Surface encoder");
        MediaCodecInfo.CodecCapabilities caps=selected.getCapabilitiesForType(mime);
        int rate=profile.requestedRate();
        if(rate>profile.fps()&&!caps.getVideoCapabilities().areSizeAndRateSupported(width,height,rate)){
            note("RATE_FALLBACK requested="+rate+" configured="+profile.fps());rate=profile.fps();
        }
        int bitrateMode=MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR;
        if(!caps.getEncoderCapabilities().isBitrateModeSupported(bitrateMode))throw new UnsupportedProfile("Requested bitrate mode unavailable; no silent fallback");
        MediaFormat f=MediaFormat.createVideoFormat(mime,width,height);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE,12000000);f.setInteger(MediaFormat.KEY_BITRATE_MODE,bitrateMode);
        f.setInteger(MediaFormat.KEY_FRAME_RATE,profile.fps());
        if(rate>0)f.setInteger(MediaFormat.KEY_OPERATING_RATE,rate);
        if(profile.maxFps>0)f.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER,(float)profile.maxFps);
        f.setFloat(MediaFormat.KEY_I_FRAME_INTERVAL,profile.idrSeconds());
        f.setInteger(MediaFormat.KEY_LATENCY,0);
        // Keep live baseline hint for comparison; Android documents it for decoders.
        if(Build.VERSION.SDK_INT>=30)f.setInteger(MediaFormat.KEY_LOW_LATENCY,1);
        f.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);f.setInteger(MediaFormat.KEY_PRIORITY,0);
        codec=MediaCodec.createByCodecName(selected.getName());
        String vendor="vendor.qti-ext-enc-low-latency.enable";
        boolean vendorAvailable=false;
        if(Build.VERSION.SDK_INT>=31&&codec.getSupportedVendorParameters().contains(vendor)){
            MediaCodec.ParameterDescriptor d=codec.getParameterDescriptor(vendor);
            vendorAvailable=d!=null&&d.getType()==MediaFormat.TYPE_INTEGER;
        }
        note("VENDOR_HINT available="+vendorAvailable+" enabled="+vendorAvailable);
        if(vendorAvailable)f.setInteger(vendor,1);
        note("ENC "+codec.getName()+" async=true requested="+f);
        codec.setCallback(new MediaCodec.Callback(){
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
                else window.observe(now,b.presentationTimeUs,b.size,(b.flags&MediaCodec.BUFFER_FLAG_KEY_FRAME)!=0);
            }
        }finally{c.releaseOutputBuffer(i,false);}
    }
    private final Runnable tick=new Runnable(){@Override public void run(){
        if(done)return;
        try{
            long now=SystemClock.elapsedRealtime();Display d=getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            float hz=d==null?-1:d.getRefreshRate();int thermal=getSystemService(PowerManager.class).getCurrentThermalStatus();
            if(SourceGameClock.failure!=null){finish("FAILED 3D "+SourceGameClock.failure);return;}
            if(thermal>=PowerManager.THERMAL_STATUS_CRITICAL){finish("THERMAL_STOP status="+thermal);return;}
            autoTick(now,hz,thermal);
        }catch(Exception e){finish("FAILED metrics "+e);}
    }};
    private int batteryTemp(){
        Intent battery=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        return battery==null?Integer.MIN_VALUE:battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Integer.MIN_VALUE);
    }
    private void noteStage(){
        int batteryTemp=batteryTemp();
        int requested=SourceProbeProfile.displayHz(stage);
        if(SourceGameClock.requestedHz!=requested)SourceGameClock.modeRequest="pending";
        SourceGameClock.requestedHz=requested;
        modeMatchedWindows=modeMismatchedWindows=0;minHz=Float.POSITIVE_INFINITY;maxHz=Float.NEGATIVE_INFINITY;
        note("STAGE_BEGIN index="+(stage+1)+"/"+SourceProbeProfile.AUTO_COUNT+" profile="+profile.id+" requestedHz="+SourceProbeProfile.displayHz(stage)+" size="+width+"x"+height+" targetFps="+profile.fps()+" batteryTempDeciC="+batteryTemp+" suiteMs="+(SystemClock.elapsedRealtime()-suiteStart));
    }
    private void autoTick(long now,float hz,int thermal) throws Exception {
        long end=SourceProbeProfile.slotEnd(suiteStart,stage);
        long warm=SourceProbeProfile.warmupEnd(suiteStart,stage);
        status="Этап "+(stage+1)+"/"+SourceProbeProfile.AUTO_COUNT+" · "+profile.id;
        int temp=batteryTemp();
        String state=skipped?"Пропущен":measuring?"Измерение":"Прогрев";
        int requestedHz=SourceProbeProfile.displayHz(stage);
        boolean hzMatch=SourceProbeProfile.matchesHz(hz,requestedHz);
        String target=profile.fps()==0?"capture":Integer.toString(profile.fps())+" FPS";
        String environment=String.format(java.util.Locale.ROOT,"%s | %dx%d @ %s | экран %.0f / %d Hz %s\nБатарея %s | thermal %d",state,width,height,target,hz,requestedHz,hzMatch?"OK":"≠",temp==Integer.MIN_VALUE?"—":String.format(java.util.Locale.ROOT,"%.1f °C",temp/10.0),thermal);
        if(!measuring||skipped)hud=environment;
        if(!skipped&&!measuring&&now>=warm){
            if(now>=end)throw new IllegalStateException("Stage missed measurement window");
            if(!SourceGameClock.hasFrames())throw new IllegalStateException("No 3D frames during warmup");
            note("SCENE_VIEWPORT "+SourceGameClock.viewport+" renderer="+SourceGameClock.renderer);
            note("WARMUP_END suiteMs="+(now-suiteStart)+" "+window.snapshot(System.nanoTime()/1000,now-last)+" "+SourceGameClock.drain(now-last));
            window=new SourceProbeWindow(profile.fps());last=now;lastCpuMs=android.os.Process.getElapsedCpuTime();measuring=true;
            note("MEASURE_BEGIN profile="+profile.id+" requestedHz="+requestedHz+" actualHz="+hz+" modeRequest="+SourceGameClock.modeRequest+" hzMatch="+hzMatch+" suiteMs="+(now-suiteStart));
        }else if(!skipped&&measuring&&now>last){
            if(hzMatch)modeMatchedWindows++;else modeMismatchedWindows++;
            minHz=Math.min(minHz,hz);maxHz=Math.max(maxHz,hz);
            long cpu=android.os.Process.getElapsedCpuTime();
            double cpuPct=100.0*(cpu-lastCpuMs)/(now-last);
            String capture=window.snapshot(System.nanoTime()/1000,now-last),scene=SourceGameClock.drain(now-last);
            int draws=SourceGameClock.drawCalls,tris=SourceGameClock.triangles;
            note("tMs="+(now-start)+" suiteMs="+(now-suiteStart)+" physicalHz="+hz+" requestedHz="+requestedHz+" hzMatch="+hzMatch+" modeRequest="+SourceGameClock.modeRequest+" thermal="+thermal+" batteryTempDeciC="+temp+
                " cpuOneCorePct="+cpuPct+" "+capture+" "+scene+" sceneDrawCalls="+draws+" sceneTriangles="+tris);
            String age95=window.lastP95Us<0?"—":String.format(java.util.Locale.ROOT,"%.1f",window.lastP95Us/1000.0);
            String age99=window.lastP99Us<0?"—":String.format(java.util.Locale.ROOT,"%.1f",window.lastP99Us/1000.0);
            hud=environment+String.format(java.util.Locale.ROOT,"\n3D submit %.1f FPS | пауза %.1f ms | %,d tri\n%s %.1f FPS | %.2f Mbps | gap %.1f ms\nВозраст P95/P99 %s/%s ms | CPU %.0f%% ядра",SourceGameClock.lastFps,SourceGameClock.lastGapUs/1000.0,tris,profile==SourceProbeProfile.CAPTURE_ONLY?"Захват":"Кодер",window.lastFps,window.lastMbps,window.lastGapUs/1000.0,age95,age99,cpuPct);
            lastCpuMs=cpu;
            last=now;
        }
        if(now>=end){
            if(skipped)note("STAGE_SKIPPED index="+(stage+1)+" profile="+profile.id);
            else {completed++;note("STAGE_END index="+(stage+1)+" profile="+profile.id+" requestedHz="+requestedHz+" hzMatchedWindows="+modeMatchedWindows+" hzMismatchedWindows="+modeMismatchedWindows+" minHz="+minHz+" maxHz="+maxHz+" requestedModeVerified="+(modeMatchedWindows>0&&modeMismatchedWindows==0)+" "+window.summary());}
            start=0;
            if(++stage==SourceProbeProfile.AUTO_COUNT){finish("COMPLETE game30matrix completed="+completed+" unsupported="+unsupported+" failed="+failed);return;}
            measuring=false;skipped=false;
            SourceGameClock.drain(0);
            display.setSurface(null);
            releaseConsumer();
            profile=SourceProbeProfile.autoStage(stage);
            window=new SourceProbeWindow(profile.fps());
            status="Этап "+(stage+1)+"/"+SourceProbeProfile.AUTO_COUNT+" · "+profile.id;hud="Прогрев";
            int nextWidth=profile.width(),nextHeight=profile.height();
            if(width!=nextWidth||height!=nextHeight){
                width=nextWidth;height=nextHeight;display.resize(width,height,dpi);
            }
            noteStage();
            try{
                prepareConsumer();
                start=last=SystemClock.elapsedRealtime();
                display.setSurface(input);
                now=SystemClock.elapsedRealtime();
                note("ATTACHED suiteMs="+(now-suiteStart)+" virtualHz="+display.getDisplay().getRefreshRate());
                if(now>=SourceProbeProfile.warmupEnd(suiteStart,stage))throw new IllegalStateException("Consumer restart exceeded warmup budget");
            }catch(UnsupportedProfile e){
                if(profile==SourceProbeProfile.BASELINE)throw e;
                releaseConsumer();skipped=true;start=0;unsupported++;note("UNSUPPORTED profile="+profile.id+" "+e.getMessage());
            }catch(IllegalArgumentException|MediaCodec.CodecException e){
                if(profile==SourceProbeProfile.BASELINE)throw e;
                display.setSurface(null);
                releaseConsumer();skipped=true;start=0;failed++;note("FAILED_START profile="+profile.id+" "+e);
            }
        }
        long next=(measuring||skipped)?SourceProbeProfile.slotEnd(suiteStart,stage):SourceProbeProfile.warmupEnd(suiteStart,stage);
        h.postDelayed(tick,Math.max(1,Math.min(1000,next-SystemClock.elapsedRealtime())));
    }
    private void releaseConsumer(){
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
