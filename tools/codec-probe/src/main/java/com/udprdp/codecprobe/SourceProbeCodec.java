package com.udprdp.codecprobe;
import android.media.*;
import android.os.*;
import java.util.Arrays;
import java.util.function.Consumer;

/** Single configuration path for both diagnostic-only source consumers. */
final class SourceProbeCodec {
    static final class UnsupportedProfile extends Exception {UnsupportedProfile(String reason){super(reason);}}
    static MediaCodec create(SourceProbeProfile profile,int width,int height,int rate,int cap,MediaCodec.Callback callback,Handler h,Consumer<String> log) throws Exception {
        return create(profile,width,height,rate,cap,callback,h,log,null);
    }
    static MediaCodec create(SourceProbeProfile profile,int width,int height,int rate,int cap,MediaCodec.Callback callback,Handler h,Consumer<String> log,EncoderSweepPlan.Stage experiment) throws Exception {
        final boolean vbvTest=experiment!=null;
        final int bitrate=vbvTest?10000000:profile.bitrate();
        String mime=profile.mime();
        MediaCodecInfo selected=null;
        for(MediaCodecInfo info:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
            if(!info.isEncoder()||!info.isHardwareAccelerated()||info.isSoftwareOnly()||!Arrays.asList(info.getSupportedTypes()).contains(mime))continue;
            try{
                MediaCodecInfo.CodecCapabilities c=info.getCapabilitiesForType(mime);
                if(!c.getVideoCapabilities().areSizeAndRateSupported(width,height,profile.fps())||!Arrays.stream(c.colorFormats).anyMatch(x->x==MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface))continue;
                if(info.getCanonicalName().equals(mime.equals("video/avc")?"c2.qti.avc.encoder":"c2.qti.hevc.encoder")&&selected==null)selected=info;
            }catch(RuntimeException e){log.accept("CAP_FAILED "+info.getName()+" "+e);}
        }
        if(selected==null)throw new UnsupportedProfile("No matching Qualcomm c2.qti hardware "+mime+" Surface encoder");
        MediaCodecInfo.CodecCapabilities caps=selected.getCapabilitiesForType(mime);
        
        if(rate>profile.fps()&&!caps.getVideoCapabilities().areSizeAndRateSupported(width,height,rate)){
            throw new UnsupportedProfile("Exact operating rate "+rate+" not advertised; no silent substitution");
        }
        int bitrateMode=(profile==SourceProbeProfile.VBR||(vbvTest&&experiment.vbr))?MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR:MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR;
        if(!caps.getVideoCapabilities().getBitrateRange().contains(bitrate))throw new UnsupportedProfile("Requested bitrate unavailable");
        log.accept("CAPABILITY canonical="+selected.getCanonicalName()+" name="+selected.getName()+" bitrateRange="+caps.getVideoCapabilities().getBitrateRange()+" qpBounds="+(Build.VERSION.SDK_INT>=31&&caps.isFeatureSupported("qp-bounds")));
        if(!caps.getEncoderCapabilities().isBitrateModeSupported(bitrateMode))throw new UnsupportedProfile("Requested bitrate mode unavailable; no silent fallback");
        MediaFormat f=MediaFormat.createVideoFormat(mime,width,height);
        if(vbvTest&&Build.VERSION.SDK_INT>=33){
            boolean stats=caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_EncodingStatistics);
            log.accept("QP_STATS_SUPPORTED "+stats);
            if(stats)f.setInteger(MediaFormat.KEY_VIDEO_ENCODING_STATISTICS_LEVEL,MediaFormat.VIDEO_ENCODING_STATISTICS_LEVEL_1);
        }
        f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        f.setInteger(MediaFormat.KEY_BIT_RATE,bitrate);f.setInteger(MediaFormat.KEY_BITRATE_MODE,bitrateMode);
        f.setInteger(MediaFormat.KEY_FRAME_RATE,profile.fps());
        if(rate>0)f.setInteger(MediaFormat.KEY_OPERATING_RATE,rate);
        
        if(cap>0)f.setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER,(float)cap);
        f.setFloat(MediaFormat.KEY_I_FRAME_INTERVAL,vbvTest?-1f:profile.idrSeconds());
        if(profile!=SourceProbeProfile.NO_LATENCY)f.setInteger(MediaFormat.KEY_LATENCY,0);
        // Keep live baseline hint for comparison; Android documents it for decoders.
        if(Build.VERSION.SDK_INT>=30&&profile!=SourceProbeProfile.NO_STD_LL)f.setInteger(MediaFormat.KEY_LOW_LATENCY,1);
        f.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);
        if(profile!=SourceProbeProfile.NO_PRIORITY)f.setInteger(MediaFormat.KEY_PRIORITY,0);
        if(profile==SourceProbeProfile.QP24){
            if(Build.VERSION.SDK_INT<31||!caps.isFeatureSupported("qp-bounds"))throw new UnsupportedProfile("qp-bounds unavailable");
            f.setInteger(MediaFormat.KEY_VIDEO_QP_I_MIN,24);
        }
        MediaCodec codec=MediaCodec.createByCodecName(selected.getName());
        try{
        String vendor="vendor.qti-ext-enc-low-latency.enable";
        boolean vendorAvailable=false;
        if(Build.VERSION.SDK_INT>=31&&codec.getSupportedVendorParameters().contains(vendor)){
            MediaCodec.ParameterDescriptor d=codec.getParameterDescriptor(vendor);
            vendorAvailable=d!=null&&d.getType()==MediaFormat.TYPE_INTEGER;
        }
        if(!vendorAvailable)throw new UnsupportedProfile("Qualcomm integer low-latency hint unavailable; no comparable control");
        boolean vendorEnabled=profile!=SourceProbeProfile.NO_VENDOR;
        boolean async=profile!=SourceProbeProfile.SYNC;
        log.accept("VENDOR_HINT available="+vendorAvailable+" enabled="+vendorEnabled);
        if(vendorEnabled)f.setInteger(vendor,1);
        if(vbvTest){
            final String count="vendor.qti-ext-enc-ltr-count.num-ltr-frames";
            for(String required:new String[]{count,"vendor.qti-ext-enc-ltr.mark-frame","vendor.qti-ext-enc-ltr.use-frame","vendor.qti-ext-enc-info-ltr.ltr-use-mark"}){
                MediaCodec.ParameterDescriptor d=codec.getSupportedVendorParameters().contains(required)?codec.getParameterDescriptor(required):null;
                if(d==null||d.getType()!=MediaFormat.TYPE_INTEGER)throw new UnsupportedProfile("Missing integer vendor parameter "+required);
            }
            f.setInteger(count,1);
            if(experiment.key!=null){
                if(EncoderSweepPlan.QTI_P_MIN.equals(experiment.key)){
                    MediaCodec.ParameterDescriptor d=codec.getSupportedVendorParameters().contains(experiment.key)
                        ?codec.getParameterDescriptor(experiment.key):null;
                    if(d==null||d.getType()!=MediaFormat.TYPE_INTEGER)
                        throw new UnsupportedProfile("Missing integer vendor parameter "+experiment.key);
                }else if(!caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_QpBounds)){
                    // Probe the public API 31 key in isolation, even if the device
                    // omits the feature. Accepted configuration alone proves nothing.
                    log.accept("UNADVERTISED_QP_BOUNDS isolated request "+experiment.key);
                }
                f.setInteger(experiment.key,experiment.value);
            }
            log.accept("SWEEP_REQUEST "+experiment.label+" key="+experiment.key+" value="+experiment.value+
                " mode="+bitrateMode+" target="+bitrate+" LTR=1 effect=UNVERIFIED");
        }
        log.accept("ENC "+codec.getName()+" canonical="+codec.getCanonicalName()+" async="+async+" requested="+f);

        if(async)codec.setCallback(callback,h);
        codec.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
        return codec;
        }catch(Exception e){try{codec.release();}catch(Exception ignored){}throw e;}
    }
}
