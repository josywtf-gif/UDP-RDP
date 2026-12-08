package com.udprdp.codecprobe;

/** Device-focused fixed screening; not an automatic production tuner. */
enum SourceProbeProfile {
    CAP60("avcCap60",60,60), CAP61("avcCap61",60,61),
    CAP63("avcCap63",60,63), CAP65("avcCap65",60,65),
    BIT8("avcRef8Mbps",60,-1), RATE60("avcRefRate60",60,-1), RATE120("avcRefRate120",60,-1),
    NO_RATE("avcRefNoRate",60,-1), NO_STD_LL("avcRefNoStdLL",60,-1), NO_LATENCY("avcRefNoLatency",60,-1),
    NO_PRIORITY("avcRefNoPriority",60,-1), NO_VENDOR("avcRefNoVendor",60,-1), QP24("avcRefQpImin24",60,-1),
    IDR5("avcRefIdr5",60,-1), IDR30("avcRefIdr30",60,-1), VBR("avcRefVbr",60,-1),
    HEVC("hevcRef",60,-1), HEVC_RATE60("hevcRefRate60",60,-1), BIT16("avcRef16Mbps",60,-1),
    HEVC_ALT("hevcAltCap",60,-2), REFERENCE("avcRef",60,-1),
    P720("avc720p60_8Mbps",60,-1), P1080_16_9("avc1080p16x9_12Mbps",60,-1),
    NATIVE30("avcNative30Cap30_16Mbps",30,30), NATIVE31("avcNative30Cap31_16Mbps",30,31),
    NATIVE_HEVC30("hevcNative30Cap30_16Mbps",30,30), NATIVE_RATE30("avcNative30Cap30Rate30_16Mbps",30,30),
    CAPTURE_ONLY("captureOnly",0,0), SYNC("avcRefSync",60,-1), REQUEST_SYNC("avcRefRequestKey",60,-1),
    CHECK_REF("finalistReference",60,70), CHECK_COMBO("finalistCapRate",60,70), FINAL("extremeFinal",60,70);

    static final int SLOT_SECONDS=60, WARMUP_SECONDS=10, FINAL_SECONDS=180, DISPLAY_HZ=60;
    private static final SourceProbeProfile[] VARIANTS={
        CAP60,CAP61,CAP63,CAP65,RATE60,RATE120,NO_RATE,NO_STD_LL,
        NO_LATENCY,NO_PRIORITY,NO_VENDOR,QP24,SYNC,BIT8,BIT16,IDR5,IDR30,VBR,
        HEVC,HEVC_RATE60,HEVC_ALT,P720,P1080_16_9,NATIVE30,NATIVE31,NATIVE_HEVC30,
        NATIVE_RATE30,REQUEST_SYNC
    };
    private static final SourceProbeProfile[] PLAN=plan();
    private static SourceProbeProfile[] plan(){
        java.util.ArrayList<SourceProbeProfile> p=new java.util.ArrayList<>();
        p.add(CAPTURE_ONLY);p.add(REFERENCE);
        for(int i=0;i<VARIANTS.length;i++){
            p.add(VARIANTS[i]);if((i+1)%3==0||i+1==VARIANTS.length)p.add(REFERENCE);
        }
        p.add(CHECK_REF);p.add(CHECK_COMBO);p.add(CHECK_COMBO);p.add(CHECK_REF);p.add(FINAL);
        return p.toArray(new SourceProbeProfile[0]);
    }
    static final int AUTO_COUNT=PLAN.length, AUTO_SECONDS=(AUTO_COUNT-1)*SLOT_SECONDS+FINAL_SECONDS;
    static SourceProbeProfile autoStage(int stage){return PLAN[stage];}
    static int durationSeconds(int stage){return PLAN[stage]==FINAL?FINAL_SECONDS:SLOT_SECONDS;}
    static long remainingMs(int stage){return stage>=AUTO_COUNT?0:((AUTO_COUNT-1-stage)*SLOT_SECONDS+FINAL_SECONDS)*1000L;}
    static boolean matchesHz(float actual){return Math.abs(actual-DISPLAY_HZ)<=1.0f;}
    boolean capCandidate(){return this==REFERENCE||this==CAP60||this==CAP61||this==CAP63||this==CAP65;}
    boolean rateCandidate(){return this==REFERENCE||this==RATE60||this==RATE120||this==NO_RATE;}
    boolean combo(){return this==CHECK_COMBO||this==FINAL;}
    final String id;
    final int targetFps,cap;
    SourceProbeProfile(String id,int targetFps,int cap){this.id=id;this.targetFps=targetFps;this.cap=cap;}
    int maxFps(){return cap==-1?70:cap==-2?60:cap;}
    String mime(){return this==HEVC||this==HEVC_RATE60||this==HEVC_ALT||this==NATIVE_HEVC30?"video/hevc":"video/avc";}
    int width(){return targetFps==30?2510:this==P720?1560:this==P1080_16_9?1920:2344;}
    int height(){return targetFps==30?1156:this==P720?720:1080;}
    int fps(){return targetFps;}
    int requestedRate(){return this==NO_RATE?0:this==RATE60||this==HEVC_RATE60?60:this==RATE120?120:this==NATIVE_RATE30?30:targetFps==30?45:targetFps==0?0:90;}
    int idrSeconds(){return this==IDR5?5:this==IDR30?30:10;}
    int bitrate(){return targetFps==0?0:targetFps==30||this==BIT16?16000000:this==P720||this==BIT8?8000000:12000000;}
}
