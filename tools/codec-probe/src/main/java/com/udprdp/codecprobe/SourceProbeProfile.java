package com.udprdp.codecprobe;

/** One source-test profile per menu item; ordinal is the existing intent index. */
enum SourceProbeProfile {
    BASELINE("baseline","База AVC 1080p60 — текущие параметры",61),
    SYNC("sync","Синхронный drain вместо callback",61),
    RATE60("rate60","Operating rate 60 вместо 90",61),
    NO_FPS_CAP("noFpsCap","Без ограничения MAX_FPS_TO_ENCODER",0),
    NO_VENDOR("noVendor","Без Qualcomm low-latency hint",61),
    P720("720p","720p60 (1560×720), тот же битрейт",61),
    CAPTURE_ONLY("captureOnly","Только захват ImageReader, без кодера",0),
    CAP63("cap63","MAX_FPS_TO_ENCODER 63",63),
    CAP65("cap65","MAX_FPS_TO_ENCODER 65",65),
    CAP70("cap70","MAX_FPS_TO_ENCODER 70",70),
    NO_RATE("noRate","Без operating-rate",61),
    NO_LOW_LATENCY("noLowLatency","Без стандартного low-latency hint",61);

    static final int AUTO=-1, SLOT_SECONDS=90, WARMUP_SECONDS=10;
    private static final SourceProbeProfile[] AUTO_STAGES={BASELINE,CAP63,CAP65,CAP70,NO_FPS_CAP,NO_RATE,NO_LOW_LATENCY,BASELINE};
    static final int AUTO_COUNT=AUTO_STAGES.length, AUTO_SECONDS=AUTO_COUNT*SLOT_SECONDS;
    static SourceProbeProfile autoStage(int stage){return AUTO_STAGES[stage];}
    static long slotEnd(long origin,int stage){return origin+(stage+1)*SLOT_SECONDS*1000L;}
    static long warmupEnd(long origin,int stage){return origin+(stage*SLOT_SECONDS+WARMUP_SECONDS)*1000L;}

    final String id,label;
    final int maxFps;
    SourceProbeProfile(String id,String label,int maxFps){
        this.id=id;this.label=label;this.maxFps=maxFps;
    }
    static SourceProbeProfile fromIndex(int index){
        SourceProbeProfile[] all=values();
        return index>=0&&index<all.length?all[index]:null;
    }
    static String[] labels(){
        SourceProbeProfile[] all=values();
        String[] result=new String[all.length];
        for(int i=0;i<all.length;i++)result[i]=all[i].label;
        return result;
    }
}
