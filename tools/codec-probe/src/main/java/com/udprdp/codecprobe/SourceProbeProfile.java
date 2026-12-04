package com.udprdp.codecprobe;

/** Device-focused fixed screening; not an automatic production tuner. */
enum SourceProbeProfile {
    BASELINE("avcCap70",60,70), CAP60("avcCap60",60,60), CAP61("avcCap61",60,61),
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
    CAPTURE_ONLY("captureOnly",0,0), SYNC("avcRefSync",60,-1), REQUEST_SYNC("avcRefRequestKey",60,-1);

    static final int SLOT_SECONDS=90, WARMUP_SECONDS=10;
    private static final SourceProbeProfile[] BLOCK={
        BASELINE,CAP60,CAP61,CAP63,CAP65,BIT8,RATE60,RATE120,NO_RATE,NO_STD_LL,
        NO_LATENCY,NO_PRIORITY,NO_VENDOR,QP24,IDR5,IDR30,VBR,HEVC,HEVC_RATE60,BIT16,
        HEVC_ALT,REFERENCE,P720,P1080_16_9,NATIVE30,NATIVE31,NATIVE_HEVC30,NATIVE_RATE30,
        CAPTURE_ONLY,SYNC,REQUEST_SYNC,BASELINE
    };
    private static final int[] DISPLAY_HZ={60,120};
    static final int AUTO_COUNT=BLOCK.length*DISPLAY_HZ.length, AUTO_SECONDS=AUTO_COUNT*SLOT_SECONDS;
    static SourceProbeProfile autoStage(int stage){return BLOCK[stage%BLOCK.length];}
    static int displayHz(int stage){return DISPLAY_HZ[stage/BLOCK.length];}
    static long slotEnd(long origin,int stage){return origin+(stage+1)*SLOT_SECONDS*1000L;}
    static long warmupEnd(long origin,int stage){return origin+(stage*SLOT_SECONDS+WARMUP_SECONDS)*1000L;}
    static boolean matchesHz(float actual,int requested){return Math.abs(actual-requested)<=1.0f;}
    final String id;
    final int targetFps,cap;
    SourceProbeProfile(String id,int targetFps,int cap){this.id=id;this.targetFps=targetFps;this.cap=cap;}
    int maxFps(int hz){return cap==-1?(hz==120?60:70):cap==-2?(hz==120?70:60):cap;}
    String mime(){return this==HEVC||this==HEVC_RATE60||this==HEVC_ALT||this==NATIVE_HEVC30?"video/hevc":"video/avc";}
    int width(){return targetFps==30?2510:this==P720?1560:this==P1080_16_9?1920:2344;}
    int height(){return targetFps==30?1156:this==P720?720:1080;}
    int fps(){return targetFps;}
    int requestedRate(){return this==NO_RATE?0:this==RATE60||this==HEVC_RATE60?60:this==RATE120?120:this==NATIVE_RATE30?30:targetFps==30?45:targetFps==0?0:90;}
    int idrSeconds(){return this==IDR5?5:this==IDR30?30:10;}
    int bitrate(){return targetFps==0?0:targetFps==30||this==BIT16?16000000:this==P720||this==BIT8?8000000:12000000;}
}
