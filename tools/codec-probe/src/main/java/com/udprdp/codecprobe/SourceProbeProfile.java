package com.udprdp.codecprobe;

/** Fixed 30-minute diagnostic matrix; requested physical modes are not guaranteed. */
enum SourceProbeProfile {
    BASELINE("baseline",60,70),
    CAP60("cap60",60,60),
    CAP61("cap61",60,61),
    CAP65("cap65",60,65),
    FPS30_CAP30("fps30cap30",30,30),
    FPS30_CAP31("fps30cap31",30,31),
    FPS30("fps30cap35",30,35),
    HEVC("hevcCap60",60,60),
    CAPTURE_ONLY("captureOnly",0,0);

    static final int SLOT_SECONDS=60, WARMUP_SECONDS=10;
    private static final SourceProbeProfile[] BLOCK={BASELINE,CAP60,CAP61,CAP65,FPS30_CAP30,FPS30_CAP31,FPS30,CAPTURE_ONLY,HEVC,BASELINE};
    private static final int[] DISPLAY_HZ={60,90,120};
    static final int AUTO_COUNT=BLOCK.length*DISPLAY_HZ.length, AUTO_SECONDS=AUTO_COUNT*SLOT_SECONDS;
    static SourceProbeProfile autoStage(int stage){return BLOCK[stage%BLOCK.length];}
    static int displayHz(int stage){return DISPLAY_HZ[stage/BLOCK.length];}
    static long slotEnd(long origin,int stage){return origin+(stage+1)*SLOT_SECONDS*1000L;}
    static long warmupEnd(long origin,int stage){return origin+(stage*SLOT_SECONDS+WARMUP_SECONDS)*1000L;}
    static boolean matchesHz(float actual,int requested){return Math.abs(actual-requested)<=1.0f;}

    final String id;
    final int maxFps,targetFps;
    SourceProbeProfile(String id,int targetFps,int maxFps){this.id=id;this.targetFps=targetFps;this.maxFps=maxFps;}
    String mime(){return this==HEVC?"video/hevc":"video/avc";}
    int width(){return 2344;}
    int height(){return 1080;}
    int fps(){return targetFps;}
    int requestedRate(){return targetFps==30?45:90;}
    int idrSeconds(){return 10;}
}
