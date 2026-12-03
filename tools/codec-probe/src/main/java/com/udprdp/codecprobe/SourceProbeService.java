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
    static final String[] LABELS=SourceProbeProfile.labels();
    static volatile boolean running;
    static volatile String status="Готов к тесту";
    private HandlerThread thread;
    private Handler h;
    private MediaProjection projection;
    private VirtualDisplay display;
    private MediaCodec codec;
    private Surface input;
    private ImageReader reader;
    private PrintWriter out;
    private SourceProbeWindow window=new SourceProbeWindow();
    private boolean automatic,measuring;
    private int stage;
    private long suiteStart;
    private long start,last;
    private SourceProbeProfile profile;
    private int duration,width,height;
    private boolean done,codecStarted;
    private final MediaProjection.Callback projectionCallback=new MediaProjection.Callback(){
        @Override public void onStop(){finish("projection stopped");}
        @Override public void onCapturedContentResize(int w,int h){note("CAPTURE_RESIZE "+w+"x"+h+" fixed canvas");}
        @Override public void onCapturedContentVisibilityChanged(boolean visible){note("CAPTURE_VISIBLE "+visible);}
    };
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent i,int flags,int id){
        if(i==null){stopSelf();return START_NOT_STICKY;}
        if(STOP.equals(i.getAction())){if(h!=null)h.post(()->finish("user stop"));else stopSelf();return START_NOT_STICKY;}
        if(running)return START_NOT_STICKY;
        Intent permission=i.getParcelableExtra("permission");
        int requested=i.getIntExtra("profile",0);automatic=requested==SourceProbeProfile.AUTO;
        profile=automatic?SourceProbeProfile.autoStage(0):SourceProbeProfile.fromIndex(requested);duration=i.getIntExtra("duration",360);
        if(permission==null||profile==null||(automatic?duration!=SourceProbeProfile.AUTO_SECONDS:(duration!=90&&duration!=360))){stopSelf();return START_NOT_STICKY;}
        try{
            NotificationManager nm=getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("source-probe","Source probe",NotificationManager.IMPORTANCE_LOW));
            PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,SourceProbeService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            PendingIntent open=PendingIntent.getActivity(this,2,new Intent(this,ProbeActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            Notification n=new Notification.Builder(this,"source-probe").setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("UDP-RDP: тест задержки").setContentText(automatic?"Автотест 12 минут. Откройте видео.":"Откройте видео или игру. Видео не сохраняется.")
                .setOngoing(true).setContentIntent(open).addAction(new Notification.Action.Builder((android.graphics.drawable.Icon)null,"Остановить",stop).build()).build();
            startForeground(61,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            running=true;status="Подготовка "+profile.id;
            thread=new HandlerThread("source-probe",android.os.Process.THREAD_PRIORITY_DISPLAY);thread.start();h=new Handler(thread.getLooper());
            h.post(()->begin(permission));
        }catch(Exception e){android.util.Log.e("SourceProbe","start failed",e);status="FAILED "+e;running=false;stopSelf();}
        return START_NOT_STICKY;
    }
    private void begin(Intent permission){
        try{
            File dir=new File(getFilesDir(),"source-reports");
            if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("report directory");
            out=new PrintWriter(new BufferedWriter(new FileWriter(new File(dir,"source-"+(automatic?"auto12":profile.id)+"-"+System.currentTimeMillis()+".txt"))));
            width=profile==SourceProbeProfile.P720?1560:CodecProbe.WIDTH;height=profile==SourceProbeProfile.P720?720:CodecProbe.HEIGHT;
            int dpi=getResources().getDisplayMetrics().densityDpi;
            note("W05-DIAG-001 "+Build.MANUFACTURER+" "+Build.MODEL+" API "+Build.VERSION.SDK_INT+" profile="+(automatic?"auto12":profile.id)+" duration="+duration+" size="+width+"x"+height+" dpi="+dpi);
            note("PTS age assumes nanoTime clock as in sender; includes capture/encode/callback. No saved pixels or source recovery. Fixed canvas; use landscape.");
            projection=getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK,permission);
            if(projection==null)throw new IllegalStateException("MediaProjection unavailable");
            projection.registerCallback(projectionCallback,h);
            if(automatic)note("AUTO_PLAN stages=8 slotSeconds=90 warmupSeconds=10; one projection/display, sequential encoders, baseline repeated last");
            if(profile==SourceProbeProfile.CAPTURE_ONLY){
                reader=ImageReader.newInstance(width,height,PixelFormat.RGBA_8888,2);
                reader.setOnImageAvailableListener(r->{
                    if(done)return;
                    try(Image image=r.acquireLatestImage()){
                        if(image!=null&&start>0)window.observe(System.nanoTime()/1000,image.getTimestamp()/1000,0,false);
                    }catch(Exception e){finish("ImageReader FAILED "+e);}
                },h);
                input=reader.getSurface();
                note("CAPTURE_ONLY: acquireLatestImage may skip images; different consumer and timestamp semantics, not exact capture latency.");
            }else configureEncoder();
            display=projection.createVirtualDisplay("UDP-RDP source probe",width,height,dpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,null,new VirtualDisplay.Callback(){
                @Override public void onPaused(){note("VD_PAUSED");}
                @Override public void onResumed(){note("VD_RESUMED");}
                @Override public void onStopped(){note("VD_STOPPED");}
            },h);
            if(display==null)throw new IllegalStateException("VirtualDisplay unavailable");
            start=last=SystemClock.elapsedRealtime();
            if(automatic){suiteStart=start;noteStage();}
            display.setSurface(input);
            note("ATTACHED virtualHz="+display.getDisplay().getRefreshRate()+" attachElapsedMs="+(SystemClock.elapsedRealtime()-start));
            h.postDelayed(tick,1000);if(profile==SourceProbeProfile.SYNC)h.post(poll);
        }catch(Exception e){finish("FAILED "+e);}
    }
    private void configureEncoder() throws Exception {
        MediaCodecInfo selected=null;
        for(MediaCodecInfo info:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
            if(!info.isEncoder()||!info.isHardwareAccelerated()||info.isSoftwareOnly()||!Arrays.asList(info.getSupportedTypes()).contains("video/avc"))continue;
            try{
                MediaCodecInfo.CodecCapabilities c=info.getCapabilitiesForType("video/avc");
                if(!c.getVideoCapabilities().areSizeAndRateSupported(width,height,60)||!Arrays.stream(c.colorFormats).anyMatch(x->x==MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface))continue;
                if(selected==null||info.getName().equals("c2.qti.avc.encoder"))selected=info;
            }catch(RuntimeException e){note("CAP_FAILED "+info.getName()+" "+e);}
        }
        if(selected==null)throw new IllegalStateException("No exact hardware AVC Surface encoder");
        MediaCodecInfo.CodecCapabilities caps=selected.getCapabilitiesForType("video/avc");
        int rate=profile==SourceProbeProfile.RATE60?60:(caps.getVideoCapabilities().areSizeAndRateSupported(width,height,90)?90:60);
        if(!caps.getEncoderCapabilities().isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR))throw new IllegalStateException("CBR unavailable; no silent fallback");
        MediaFormat f=MediaFormat.createVideoFormat("video/avc",width,height);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE,12000000);f.setInteger(MediaFormat.KEY_BITRATE_MODE,MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
        f.setInteger(MediaFormat.KEY_FRAME_RATE,60);
        if(profile!=SourceProbeProfile.NO_RATE)f.setInteger(MediaFormat.KEY_OPERATING_RATE,rate);
        if(profile.maxFps>0)f.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER,(float)profile.maxFps);
        f.setFloat(MediaFormat.KEY_I_FRAME_INTERVAL,10f);f.setInteger(MediaFormat.KEY_LATENCY,0);
        // Keep live baseline hint for comparison; Android documents it for decoders.
        if(Build.VERSION.SDK_INT>=30&&profile!=SourceProbeProfile.NO_LOW_LATENCY)f.setInteger(MediaFormat.KEY_LOW_LATENCY,1);
        f.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);f.setInteger(MediaFormat.KEY_PRIORITY,0);
        codec=MediaCodec.createByCodecName(selected.getName());
        String vendor="vendor.qti-ext-enc-low-latency.enable";
        if(profile!=SourceProbeProfile.NO_VENDOR&&Build.VERSION.SDK_INT>=31&&codec.getSupportedVendorParameters().contains(vendor)){
            MediaCodec.ParameterDescriptor d=codec.getParameterDescriptor(vendor);
            if(d!=null&&d.getType()==MediaFormat.TYPE_INTEGER)f.setInteger(vendor,1);
        }
        note("ENC "+codec.getName()+" async="+(profile!=SourceProbeProfile.SYNC)+" requested="+f);
        if(profile!=SourceProbeProfile.SYNC)codec.setCallback(new MediaCodec.Callback(){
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
    private final MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
    private final Runnable poll=new Runnable(){@Override public void run(){
        if(done)return;
        try{int i=codec.dequeueOutputBuffer(info,5000);
            if(i>=0)observe(codec,i,info);else if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED)note("OUTPUT "+codec.getOutputFormat());
            h.post(this);
        }catch(Exception e){finish("FAILED poll "+e);}
    }};
    private final Runnable tick=new Runnable(){@Override public void run(){
        if(done)return;
        try{
            long now=SystemClock.elapsedRealtime();Display d=getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            float hz=d==null?-1:d.getRefreshRate();int thermal=getSystemService(PowerManager.class).getCurrentThermalStatus();
            if(automatic){autoTick(now,hz,thermal);return;}
            long elapsed=now-start;note("tMs="+elapsed+" physicalHz="+hz+" thermal="+thermal+" "+window.snapshot(System.nanoTime()/1000,now-last));
            last=now;status=profile.id+": "+elapsed/1000+"/"+duration+" с";
            if(elapsed>=duration*1000L)finish("COMPLETE timed run");else h.postDelayed(this,1000);
        }catch(Exception e){finish("FAILED metrics "+e);}
    }};
    private void noteStage(){
        note("STAGE_BEGIN index="+(stage+1)+"/"+SourceProbeProfile.AUTO_COUNT+" profile="+profile.id+" suiteMs="+(SystemClock.elapsedRealtime()-suiteStart));
    }
    private void autoTick(long now,float hz,int thermal) throws Exception {
        long end=SourceProbeProfile.slotEnd(suiteStart,stage);
        long warm=SourceProbeProfile.warmupEnd(suiteStart,stage);
        status="Автотест "+(stage+1)+"/"+SourceProbeProfile.AUTO_COUNT+" "+profile.id+": "+Math.min(duration,(now-suiteStart)/1000)+"/"+duration+" с";
        if(!measuring&&now>=warm){
            if(now>=end)throw new IllegalStateException("Stage missed measurement window");
            note("WARMUP_END suiteMs="+(now-suiteStart)+" "+window.snapshot(System.nanoTime()/1000,now-last));
            window=new SourceProbeWindow();last=now;measuring=true;
            note("MEASURE_BEGIN profile="+profile.id+" suiteMs="+(now-suiteStart));
        }else if(measuring&&now>last){
            note("tMs="+(now-start)+" suiteMs="+(now-suiteStart)+" physicalHz="+hz+" thermal="+thermal+" "+window.snapshot(System.nanoTime()/1000,now-last));
            last=now;
        }
        if(now>=end){
            note("STAGE_END index="+(stage+1)+" profile="+profile.id+" "+window.summary());
            start=0;
            if(++stage==SourceProbeProfile.AUTO_COUNT){finish("COMPLETE auto12");return;}
            measuring=false;
            display.setSurface(null);
            releaseEncoder();
            window=new SourceProbeWindow();
            profile=SourceProbeProfile.autoStage(stage);
            noteStage();
            configureEncoder();
            start=last=SystemClock.elapsedRealtime();
            display.setSurface(input);
            now=SystemClock.elapsedRealtime();
            note("ATTACHED suiteMs="+(now-suiteStart)+" virtualHz="+display.getDisplay().getRefreshRate());
            if(now>=SourceProbeProfile.warmupEnd(suiteStart,stage))throw new IllegalStateException("Encoder restart exceeded warmup budget");
        }
        long next=measuring?SourceProbeProfile.slotEnd(suiteStart,stage):SourceProbeProfile.warmupEnd(suiteStart,stage);
        h.postDelayed(tick,Math.max(1,Math.min(1000,next-SystemClock.elapsedRealtime())));
    }
    private void releaseEncoder(){
        MediaCodec previous=codec;codec=null;
        boolean started=codecStarted;codecStarted=false;
        try{
            if(previous!=null){try{if(started)previous.stop();}finally{previous.release();}}
        }finally{
            if(input!=null&&reader==null){input.release();input=null;}
        }
    }
    private void note(String s){android.util.Log.i("SourceProbe",s);if(out!=null){out.println(s);out.flush();}}
    private void finish(String reason){
        if(done)return;done=true;
        if(h!=null)h.removeCallbacksAndMessages(null);
        if(start>0){long now=SystemClock.elapsedRealtime();if(now>last)note((automatic&&!measuring?"FINAL_WARMUP":"FINAL")+" tMs="+(now-start)+" "+window.snapshot(System.nanoTime()/1000,now-last));
            if(automatic)note("STAGE_INCOMPLETE index="+(stage+1)+" profile="+profile.id+" measuring="+measuring+" "+window.summary());}
        note("END "+reason);
        if(display!=null){try{display.release();}catch(Exception ignored){}display=null;}
        if(projection!=null){try{projection.unregisterCallback(projectionCallback);projection.stop();}catch(Exception ignored){}projection=null;}
        try{releaseEncoder();}catch(Exception e){android.util.Log.w("SourceProbe","encoder cleanup",e);}
        if(reader!=null){try{reader.close();}catch(Exception ignored){}reader=null;}
        if(input!=null){try{input.release();}catch(Exception ignored){}input=null;}
        if(out!=null){out.close();out=null;}
        status=reason;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();if(thread!=null)thread.quitSafely();running=false;
    }
    @Override public void onDestroy(){if(h!=null)h.post(()->finish("service destroyed"));super.onDestroy();}
}
