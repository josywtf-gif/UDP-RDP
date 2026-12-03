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
    CAP70("cap70","MAX_FPS_TO_ENCODER 70",70);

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
