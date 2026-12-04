package com.udprdp.codecprobe;

/** Diagnostic profiles, private to the single automatic source sweep. */
enum SourceProbeProfile {
    BASELINE("baseline",70),
    SYNC("sync",70),
    RATE60("rate60",70),
    RATE120("rate120",70),
    NO_VENDOR("noVendor",70),
    NO_RATE("noRate",70),
    NO_LOW_LATENCY("noLowLatency",70),
    NO_LATENCY("noLatency",70),
    CAP61("cap61",61),
    CAP65("cap65",65),
    CAP75("cap75",75),
    HEVC("hevc",70),
    P1080_16_9("1080p16x9",70),
    P720("720p",70),
    IDR30("idr30",70),
    VBR("vbr",70),
    FPS30("fps30",35),
    CAPTURE_ONLY("captureOnly",0);

    static final int SLOT_SECONDS=90, WARMUP_SECONDS=10;
    private static final SourceProbeProfile[] AUTO_STAGES={BASELINE,SYNC,RATE60,RATE120,NO_VENDOR,NO_RATE,NO_LOW_LATENCY,NO_LATENCY,CAP61,CAP65,CAP75,BASELINE,HEVC,P1080_16_9,P720,IDR30,VBR,FPS30,CAPTURE_ONLY,BASELINE};
    static final int AUTO_COUNT=AUTO_STAGES.length, AUTO_SECONDS=AUTO_COUNT*SLOT_SECONDS;
    static SourceProbeProfile autoStage(int stage){return AUTO_STAGES[stage];}
    static long slotEnd(long origin,int stage){return origin+(stage+1)*SLOT_SECONDS*1000L;}
    static long warmupEnd(long origin,int stage){return origin+(stage*SLOT_SECONDS+WARMUP_SECONDS)*1000L;}

    final String id;
    final int maxFps;
    SourceProbeProfile(String id,int maxFps){this.id=id;this.maxFps=maxFps;}
    String mime(){return this==HEVC?"video/hevc":"video/avc";}
    int width(){return this==P720?1560:this==P1080_16_9?1920:2344;}
    int height(){return this==P720?720:1080;}
    int fps(){return this==FPS30?30:60;}
    int requestedRate(){return this==RATE60?60:this==RATE120?120:this==NO_RATE?0:this==FPS30?45:90;}
    int idrSeconds(){return this==IDR30?30:10;}
}
