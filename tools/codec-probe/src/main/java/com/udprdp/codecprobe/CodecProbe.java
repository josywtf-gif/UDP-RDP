package com.udprdp.codecprobe;

import android.media.*;
import android.opengl.*;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Surface;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.function.Consumer;

/** Standalone experiment, not linked to sender or receiver. */
final class CodecProbe {
    static final int WIDTH=2344, HEIGHT=1080, FPS=60, BITRATE=12000000, FRAMES=180;
    static final String[] MIMES={"video/avc","video/hevc"};
    static final String[] MODES={"baseline","layers","refresh","ltr"};
    private static final String LTR_COUNT="vendor.qti-ext-enc-ltr-count.num-ltr-frames";
    private static final String LTR_MARK="vendor.qti-ext-enc-ltr.mark-frame";
    private static final String LTR_USE="vendor.qti-ext-enc-ltr.use-frame";
    private static final String LTR_RESPONSE="vendor.qti-ext-enc-info-ltr.ltr-use-mark";
    private static final String LTR_COUNTER="vendor.qti-ext-enc-info-ltr.counter";
    private static final class LtrUnsupported extends Exception { LtrUnsupported(String message){super(message);} }
    static String name(String mime,String mode) { return (mime.equals("video/avc")?"avc":"hevc")+"-"+mode+".mp4"; }
    static boolean sampleName(String name) {
        for(String mime:MIMES)for(String mode:MODES)if(name(mime,mode).equals(name))return true;
        return false;
    }
    static void check(boolean ok,String message) { if(!ok)throw new IllegalStateException(message); }
    static void notCancelled() throws InterruptedException {
        if(Thread.currentThread().isInterrupted())throw new InterruptedException("cancelled");
    }
    static MediaCodecInfo select(String mime,boolean encoder,Consumer<String> log) {
        MediaCodecInfo chosen=null;
        Set<String> seen=new HashSet<>();
        for(MediaCodecInfo info:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if(info.isEncoder()!=encoder || !seen.add(info.getCanonicalName()))continue;
            if(!Arrays.asList(info.getSupportedTypes()).contains(mime))continue;
            try {
                MediaCodecInfo.CodecCapabilities caps=info.getCapabilitiesForType(mime);
                boolean exact=caps.getVideoCapabilities().areSizeAndRateSupported(WIDTH,HEIGHT,FPS);
                boolean surface=Arrays.stream(caps.colorFormats).anyMatch(x->x==MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                StringBuilder profiles=new StringBuilder();
                for(MediaCodecInfo.CodecProfileLevel p:caps.profileLevels)profiles.append(p.profile).append('/').append(p.level).append(' ');
                log.accept("CAP "+mime+" "+(encoder?"ENC ":"DEC ")+info.getName()+" hardware="+info.isHardwareAccelerated()+" exact="+exact+" surface="+surface+" intraRefresh="+caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_IntraRefresh)+" profiles="+profiles);
                if(info.isHardwareAccelerated()&&!info.isSoftwareOnly()&&exact&&(!encoder||surface)) {
                    if(chosen==null || preferred(info,mime,encoder))chosen=info;
                }
            } catch(RuntimeException e) { log.accept("CAP query failed "+info.getName()+" "+e); }
        }
        return chosen;
    }
    private static boolean preferred(MediaCodecInfo info,String mime,boolean encoder) {
        return encoder ? info.getName().equals(mime.equals("video/avc")?"c2.qti.avc.encoder":"c2.qti.hevc.encoder")
            : info.getName().equals("OMX.realtek.video.decoder");
    }
    // Isolated discovery: names/types plus a capability-query-only configure, never start/capture.
    static void frameControlCapabilities(Consumer<String> log) throws InterruptedException {
        log.accept("FRAME_CONTROL_CAPABILITIES "+Build.MANUFACTURER+" "+Build.MODEL+" API="+Build.VERSION.SDK_INT);
        if(Build.VERSION.SDK_INT<31){log.accept("UNSUPPORTED: vendor discovery requires API 31+");return;}
        Set<String> seen=new HashSet<>();
        for(MediaCodecInfo info:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
            notCancelled();
            if(!info.isEncoder()||!info.isHardwareAccelerated()||info.isSoftwareOnly())continue;
            String name=info.getCanonicalName();
            if(!name.startsWith("c2.qti.")&&!name.startsWith("c2.qcom.")&&!name.startsWith("OMX.qcom."))continue;
            for(String mime:MIMES){
                if(!Arrays.asList(info.getSupportedTypes()).contains(mime)||!seen.add(name+" "+mime))continue;
                MediaCodec codec=null;
                try {
                    MediaCodecInfo.CodecCapabilities caps=info.getCapabilitiesForType(mime);
                    MediaCodecInfo.EncoderCapabilities enc=caps.getEncoderCapabilities();
                    log.accept("ENC "+name+" mime="+mime+" 1080p60="+caps.getVideoCapabilities().areSizeAndRateSupported(1920,1080,60)+" bitrateRange="+caps.getVideoCapabilities().getBitrateRange()+" CBR="+enc.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)+" qpBounds="+caps.isFeatureSupported("qp-bounds"));
                    codec=MediaCodec.createByCodecName(info.getName());
                    List<String> keys=new ArrayList<>(codec.getSupportedVendorParameters());
                    Collections.sort(keys);
                    log.accept("VENDOR_COUNT "+keys.size());
                    for(String key:keys){
                        notCancelled();
                        try {
                            MediaCodec.ParameterDescriptor d=codec.getParameterDescriptor(key);
                            log.accept("VENDOR "+key+" type="+(d==null?"unknown":Integer.toString(d.getType())));
                        } catch(RuntimeException e){log.accept("DESCRIPTOR_FAILED "+key+" "+e);}
                    }
                    log.accept("ENUMERATION_COMPLETE "+name+" "+mime);
                    notCancelled();
                    queryVendorRanges(codec,mime,keys,log);
                } catch(java.io.IOException | RuntimeException e){log.accept("ENUMERATION_FAILED "+name+" "+mime+" "+e);}
                finally{if(codec!=null)try{codec.release();}catch(RuntimeException e){log.accept("RELEASE_FAILED "+e);}}
            }
        }
        if(seen.isEmpty())log.accept("NO_MATCHING_QUALCOMM_ENCODER");
        log.accept("END: advertised names/types and returned static ranges only; writable state, units and firmware effect are NOT_MEASURED");
    }
    // Protocol documented in Qualcomm QMediaCodecCapabilities (QtiVideoExt, BSD-3-Clause).
    // https://github.com/qualcomm/android-on-snapdragon/blob/master/video/libraries/QtiVideoExt/src/main/java/qti/video/QMediaCodecCapabilities.java
    private static void queryVendorRanges(MediaCodec codec,String mime,List<String> keys,Consumer<String> log) {
        final String query="vendor.qti-ext-caps-query-input.value";
        final String result="vendor.qti-ext-caps-query-output.value";
        final String tag=codec.getCanonicalName()+" "+mime;
        try {
            if(!keys.contains(query)||!keys.contains(result)){
                log.accept("RANGE_QUERY_UNSUPPORTED "+tag+" missing capability query keys");return;
            }
            MediaCodec.ParameterDescriptor in=codec.getParameterDescriptor(query),out=codec.getParameterDescriptor(result);
            if(in==null||out==null||in.getType()!=MediaFormat.TYPE_STRING||out.getType()!=MediaFormat.TYPE_STRING){
                log.accept("RANGE_QUERY_UNSUPPORTED "+tag+" unexpected descriptor types");return;
            }
            // Qualcomm's documented discovery format; no encoder start or Surface is needed.
            codec.reset();
            codec.subscribeToVendorParameters(Collections.singletonList(result));
            MediaFormat f=MediaFormat.createVideoFormat(mime,512,512);
            f.setInteger(MediaFormat.KEY_BIT_RATE,2000000);
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,2);
            f.setInteger(MediaFormat.KEY_FRAME_RATE,30);
            f.setString(query,"[\"vendor.*\"]");
            log.accept("RANGE_QUERY_BEGIN "+tag+" config=512x512@30 2Mbps; configure only");
            codec.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
            MediaFormat response=codec.getOutputFormat();
            if(!response.containsKey(result)){
                log.accept("RANGE_QUERY_UNAVAILABLE "+tag+" no output key");return;
            }
            String raw=response.getString(result);
            if(raw==null||raw.trim().isEmpty()){
                log.accept("RANGE_QUERY_UNAVAILABLE "+tag+" empty output");return;
            }
            // Preserve the returned JSON, including nested fields and flags; do not infer units.
            log.accept("RANGE_JSON "+tag+" "+raw);
            org.json.JSONObject parsed=new org.json.JSONObject(raw);
            if(parsed.length()==0){
                log.accept("RANGE_QUERY_UNAVAILABLE "+tag+" empty JSON object");return;
            }
            log.accept("RANGE_QUERY_COMPLETE "+tag+"; static ranges only, not proof of writeability");
        }catch(org.json.JSONException|RuntimeException e){
            log.accept("RANGE_QUERY_FAILED "+tag+" "+e);
        }
    }
    static void runLocal(File dir,Surface output,Consumer<String> log) throws Exception {
        log.accept("W01.1 "+Build.MANUFACTURER+" "+Build.MODEL+" API "+Build.VERSION.SDK_INT+" "+WIDTH+"x"+HEIGHT+" "+FPS+" fps "+BITRATE+" bps");
        for(String mime:MIMES) {
            notCancelled();
            MediaCodecInfo encoder=select(mime,true,log);
            MediaCodecInfo decoder=select(mime,false,log);
            for(String mode:MODES) {
                notCancelled();
                File target=new File(dir,name(mime,mode));
                if(target.exists()&&!target.delete())throw new java.io.IOException("Cannot replace old probe sample");
                if(encoder==null) {log.accept(mime+" "+mode+" UNSUPPORTED: no advertised hardware surface encoder for exact mode");continue;}
                boolean completed=false;
                try {
                    encode(encoder,mime,mode,target,log);
                    completed=true;
                    if(decoder!=null){
                        decode(target,decoder,output,log);
                        if(mode.equals("ltr") || mode.equals("baseline"))decodeGap(target,decoder,output,log);
                    }
                    else log.accept("DECODE UNVERIFIED: no advertised exact hardware decoder");
                } catch(InterruptedException e) {throw e;}
                catch(LtrUnsupported e) {log.accept(mime+" "+mode+" UNSUPPORTED: "+e.getMessage());}
                catch(Exception e) {log.accept(mime+" "+mode+" FAILED: "+e);}
                finally {if(!completed)target.delete();}
            }
        }
        log.accept("Local probe finished. Final SUPPORTED/IGNORED decision requires bitstream review and smartphone samples decoded on TV.");
    }
    private static void encode(MediaCodecInfo info,String mime,String mode,File file,Consumer<String> log) throws Exception {
        MediaCodecInfo.CodecCapabilities caps=info.getCapabilitiesForType(mime);
        MediaFormat f=MediaFormat.createVideoFormat(mime,WIDTH,HEIGHT);
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE,BITRATE);
        f.setInteger(MediaFormat.KEY_FRAME_RATE,FPS);
        f.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);
        f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,10);
        if(caps.getEncoderCapabilities().isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR))
            f.setInteger(MediaFormat.KEY_BITRATE_MODE,MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
        if(mode.equals("layers"))f.setString(MediaFormat.KEY_TEMPORAL_LAYERING,"android.generic.2");
        if(mode.equals("refresh"))f.setInteger(MediaFormat.KEY_INTRA_REFRESH_PERIOD,30);
        log.accept("ENC "+info.getName()+" "+mode+" requested="+f);
        MediaCodec codec=null;Surface input=null;Egl egl=null;MediaMuxer mux=null;
        boolean muxStarted=false, eos=false;int track=-1,frames=0;
        long bytes=0, started=SystemClock.elapsedRealtime();
        int[] metadataLayers=new int[8];
        LayerEvidence evidence=new LayerEvidence();
        final boolean ltr=mode.equals("ltr");
        try {
            codec=MediaCodec.createByCodecName(info.getName());
            if(ltr) {
                if(Build.VERSION.SDK_INT<31)throw new LtrUnsupported("vendor parameter API requires Android 12+");
                List<String> supported=codec.getSupportedVendorParameters();
                for(String key:Arrays.asList(LTR_COUNT,LTR_MARK,LTR_USE,LTR_RESPONSE)) {
                    MediaCodec.ParameterDescriptor descriptor=supported.contains(key)?codec.getParameterDescriptor(key):null;
                    if(descriptor==null||descriptor.getType()!=MediaFormat.TYPE_INTEGER)throw new LtrUnsupported("missing integer parameter "+key);
                }
                f.setInteger(LTR_COUNT,1);
                List<String> observed=new ArrayList<>(Collections.singletonList(LTR_RESPONSE));
                if(supported.contains(LTR_COUNTER)) {
                    MediaCodec.ParameterDescriptor counter=codec.getParameterDescriptor(LTR_COUNTER);
                    if(counter!=null&&counter.getType()==MediaFormat.TYPE_INTEGER)observed.add(LTR_COUNTER);
                }
                codec.subscribeToVendorParameters(observed);
                log.accept("LTR configured request: slots=1; mark=30; use=90; slot=0; observed="+observed);
            }
            codec.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
            input=codec.createInputSurface();
            egl=new Egl(input);
            codec.start();
            log.accept("ENC actual input="+codec.getInputFormat());
            mux=new MediaMuxer(file.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            MediaCodec.BufferInfo b=new MediaCodec.BufferInfo();
            int submitted=0;
            long begin=System.nanoTime();
            boolean signaled=false;
            while(!eos) {
                notCancelled();
                check(SystemClock.elapsedRealtime()-started<25000,"encode timeout");
                if(submitted<FRAMES) {
                    if(ltr && LtrProbePlan.command(submitted)!=null) {
                        Bundle command=new Bundle();
                        String key=LtrProbePlan.command(submitted)==LtrProbePlan.Command.MARK?LTR_MARK:LTR_USE;
                        command.putInt(key,0);codec.setParameters(command);
                        log.accept("LTR request "+key+" slot=0 inputIndex="+submitted+" ptsUs="+LtrProbePlan.ptsUs(submitted));
                    }
                    egl.draw(submitted);
                    submitted++;
                    long wait=begin+submitted*1000000000L/FPS-System.nanoTime();
                    if(wait>1000000)Thread.sleep(wait/1000000);
                } else if(!signaled) { codec.signalEndOfInputStream();signaled=true; }
                for(int burst=0;burst<32;burst++) {
                    int ix=codec.dequeueOutputBuffer(b,signaled?10000:0);
                    if(ix==MediaCodec.INFO_TRY_AGAIN_LATER)break;
                    if(ix==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat actual=codec.getOutputFormat();
                        log.accept("ENC actual output="+actual);
                        if(!muxStarted) {track=mux.addTrack(actual);mux.start();muxStarted=true;}
                        continue;
                    }
                    if(ix<0)continue;
                    try {
                        if(b.size>0&&(b.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0) {
                            ByteBuffer data=Objects.requireNonNull(codec.getOutputBuffer(ix));
                            data.position(b.offset);data.limit(b.offset+b.size);
                            evidence.inspect(data,mime.equals("video/hevc"));
                            MediaFormat per=codec.getOutputFormat(ix);
                            if(ltr)log.accept("LTR output index="+frames+" ptsUs="+b.presentationTimeUs+" key="+((b.flags&MediaCodec.BUFFER_FLAG_KEY_FRAME)!=0)+" response="+(per.containsKey(LTR_RESPONSE)?per.getInteger(LTR_RESPONSE):"absent")+" counter="+(per.containsKey(LTR_COUNTER)?per.getInteger(LTR_COUNTER):"absent"));
                            if(per.containsKey("temporal-layer-id")) {
                                int id=per.getInteger("temporal-layer-id");
                                if(id>=0&&id<metadataLayers.length)metadataLayers[id]++;
                            }
                            check(muxStarted,"missing output format");
                            mux.writeSampleData(track,data,b);
                            frames++;bytes+=b.size;
                        }
                        eos=(b.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
                    } finally {codec.releaseOutputBuffer(ix,false);}
                    if(eos)break;
                }
            }
            check(muxStarted&&frames==FRAMES,"incomplete sample "+frames+"/"+FRAMES);
            mux.stop();muxStarted=false;
            log.accept("ENC "+mime+" "+mode+" COMPLETE frames="+frames+" bytes="+bytes+" elapsedMs="+(SystemClock.elapsedRealtime()-started)+" "+evidence+" metadataLayers="+Arrays.toString(metadataLayers));
            if(mode.equals("layers"))log.accept("TEMPORAL "+(evidence.twoLayers()?"BITSTREAM_LAYER_EVIDENCE":"UNVERIFIED")+"; dependency and TV decoding still required");
            if(mode.equals("refresh"))log.accept("INTRA_REFRESH UNVERIFIED: output key alone does not establish intra block cycling; inspect exported bitstream against baseline");
            if(ltr)log.accept("LTR UNVERIFIED: verify exact marked/used AU and decoded pixels against the intact LTR sample.");
        } finally {
            if(mux!=null) {if(muxStarted)try{mux.stop();}catch(Exception ignored){} try{mux.release();}catch(Exception ignored){}}
            if(egl!=null)egl.close();
            if(codec!=null) {try{codec.stop();}catch(Exception ignored){} try{codec.release();}catch(Exception ignored){}}
            if(input!=null)input.release();
        }
    }
    static void decode(File file,MediaCodecInfo preferred,Surface output,Consumer<String> log) throws Exception {
        decodeInternal(file,preferred,output,log,false);
    }
    static void decodeGap(File file,MediaCodecInfo preferred,Surface output,Consumer<String> log) throws Exception {
        decodeInternal(file,preferred,output,log,true);
    }
    private static void decodeInternal(File file,MediaCodecInfo preferred,Surface output,Consumer<String> log,boolean gap) throws Exception {
        check(output.isValid(),"decoder output Surface unavailable");
        MediaExtractor extractor=new MediaExtractor();
        MediaCodec codec=null;
        try {
            extractor.setDataSource(file.getAbsolutePath());
            int track=-1;MediaFormat f=null;
            for(int i=0;i<extractor.getTrackCount();i++){
                MediaFormat candidate=extractor.getTrackFormat(i);
                if(candidate.getString(MediaFormat.KEY_MIME).startsWith("video/")){track=i;f=candidate;break;}
            }
            check(track>=0,"no video track");
            String mime=f.getString(MediaFormat.KEY_MIME);
            check(f.getInteger(MediaFormat.KEY_WIDTH)==WIDTH&&f.getInteger(MediaFormat.KEY_HEIGHT)==HEIGHT&&Arrays.asList(MIMES).contains(mime),"unexpected sample format");
            MediaCodecInfo info=preferred!=null?preferred:select(mime,false,log);
            if(info==null){log.accept("DECODE "+file.getName()+" UNSUPPORTED exact hardware decoder");return;}
            extractor.selectTrack(track);
            codec=MediaCodec.createByCodecName(info.getName());
            log.accept("DECODE "+file.getName()+" "+info.getName()+" input="+f);
            codec.configure(f,output,null,0);codec.start();
            boolean inputEnd=false,outputEnd=false;
            int sent=0,received=0,skipped=0;
            if(gap)log.accept("GAP DECODE "+file.getName()+": omit input indices 60..89; no decoder flush");
            long started=SystemClock.elapsedRealtime();
            MediaCodec.BufferInfo b=new MediaCodec.BufferInfo();
            while(!outputEnd) {
                notCancelled();check(output.isValid(),"Surface lost");check(SystemClock.elapsedRealtime()-started<20000,"decode timeout");
                if(!inputEnd) {
                    while(gap && LtrProbePlan.omit(sent+skipped) && extractor.getSampleTime()>=0){extractor.advance();skipped++;}
                    int ix=codec.dequeueInputBuffer(1000);
                    if(ix>=0) {
                        ByteBuffer data=Objects.requireNonNull(codec.getInputBuffer(ix));data.clear();
                        int n=extractor.readSampleData(data,0);
                        if(n<0){codec.queueInputBuffer(ix,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputEnd=true;}
                        else {codec.queueInputBuffer(ix,0,n,extractor.getSampleTime(),0);extractor.advance();sent++;}
                    }
                }
                int ix=codec.dequeueOutputBuffer(b,1000);
                if(ix==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED)log.accept("DEC actual output="+codec.getOutputFormat());
                if(ix>=0) {
                    boolean picture=b.size>0&&(b.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0;
                    if(picture)received++;
                    outputEnd=(b.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
                    codec.releaseOutputBuffer(ix,picture);
                }
            }
            int expected=FRAMES-(gap?LtrProbePlan.GAP_COUNT:0);
            check(sent==expected&&skipped==(gap?LtrProbePlan.GAP_COUNT:0)&&received==sent,"decoded "+received+"/"+sent+" expected "+expected+" skipped="+skipped);
            log.accept((gap?"GAP DECODE ":"DECODE ")+file.getName()+" COMPLETE "+received+"/"+sent+" skipped="+skipped+" (decoder output count, not pixel integrity or panel presentation)");
        } finally {
            if(codec!=null){try{codec.stop();}catch(Exception ignored){}try{codec.release();}catch(Exception ignored){}}
            extractor.release();
        }
    }
    /** Deterministic hardware-rendered surface input with monotonic 60 fps PTS. */
    private static final class Egl implements AutoCloseable {
        EGLDisplay display=EGL14.EGL_NO_DISPLAY;
        EGLContext context=EGL14.EGL_NO_CONTEXT;
        EGLSurface surface=EGL14.EGL_NO_SURFACE;
        Egl(Surface target) {
            try {
                display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
                check(display!=EGL14.EGL_NO_DISPLAY,"EGL display");
                int[] version=new int[2];
                check(EGL14.eglInitialize(display,version,0,version,1),"EGL initialize");
                EGLConfig[] configs=new EGLConfig[1];int[] count=new int[1];
                int[] attrs={EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_WINDOW_BIT,0x3142,1,EGL14.EGL_NONE};
                check(EGL14.eglChooseConfig(display,attrs,0,configs,0,1,count,0)&&count[0]>0,"EGL recordable config");
                context=EGL14.eglCreateContext(display,configs[0],EGL14.EGL_NO_CONTEXT,new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE},0);
                check(context!=EGL14.EGL_NO_CONTEXT,"EGL context");
                surface=EGL14.eglCreateWindowSurface(display,configs[0],target,new int[]{EGL14.EGL_NONE},0);
                check(surface!=EGL14.EGL_NO_SURFACE&&EGL14.eglMakeCurrent(display,surface,surface,context),"EGL surface/current");
            } catch(RuntimeException e){close();throw e;}
        }
        void draw(int i) {
            GLES20.glViewport(0,0,WIDTH,HEIGHT);
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            GLES20.glClearColor(0.08f,0.12f,0.17f,1);GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
            for(int j=0;j<20;j++){
                int x=(i*19+j*113)%(WIDTH-96),y=(i*7+j*53)%(HEIGHT-96);
                GLES20.glScissor(x,y,96,96);
                GLES20.glClearColor((j%3)/2f,((j+1)%3)/2f,((j+2)%3)/2f,1);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            }
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            check(EGLExt.eglPresentationTimeANDROID(display,surface,i*1000000000L/FPS),"EGL timestamp");
            check(EGL14.eglSwapBuffers(display,surface),"EGL swap");
        }
        public void close() {
            if(display==EGL14.EGL_NO_DISPLAY)return;
            EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);
            if(surface!=EGL14.EGL_NO_SURFACE)EGL14.eglDestroySurface(display,surface);
            if(context!=EGL14.EGL_NO_CONTEXT)EGL14.eglDestroyContext(display,context);
            EGL14.eglReleaseThread();EGL14.eglTerminate(display);display=EGL14.EGL_NO_DISPLAY;
        }
    }
}
