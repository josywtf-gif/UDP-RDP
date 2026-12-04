package com.udprdp.codecprobe;

/** Shared monotonic clock and bounded counters; no worker, queue or frame storage. */
final class SourceGameClock {
    private static volatile long origin=-1;
    static volatile String failure;
    static volatile String viewport="unavailable",renderer="unavailable";
    static volatile int drawCalls,triangles,requestedHz=60;
    static volatile String modeRequest="pending";
    static volatile double lastFps;
    static volatile long lastGapUs;
    private static long frames,previousNs,maxGapNs;
    static synchronized void reset(){origin=-1;failure=null;viewport=renderer="unavailable";drawCalls=triangles=0;requestedHz=60;modeRequest="pending";lastFps=0;lastGapUs=0;frames=previousNs=maxGapNs=0;}
    static synchronized void begin(long now){origin=now;frames=previousNs=maxGapNs=0;}
    static long remainingMs(long now){
        long start=origin;
        return start<0?SourceProbeProfile.AUTO_SECONDS*1000L:Math.max(0,SourceProbeProfile.AUTO_SECONDS*1000L-Math.max(0,now-start));
    }
    static long phaseMs(long now){
        long start=origin;
        return start<0?0:Math.max(0,now-start)%(SourceProbeProfile.SLOT_SECONDS*1000L);
    }
    static synchronized void frame(long nowNs){
        if(origin<0)return;
        if(previousNs>0)maxGapNs=Math.max(maxGapNs,nowNs-previousNs);
        previousNs=nowNs;frames++;
    }
    static synchronized boolean hasFrames(){return frames>0;}
    static synchronized String drain(long dtMs){
        double fps=dtMs>0?1000.0*frames/dtMs:0.0;
        if(dtMs>0){lastFps=fps;lastGapUs=maxGapNs/1000;}
        String result="sceneFrames="+frames+" sceneSubmitFps="+fps+" sceneMaxSubmitGapUs="+maxGapNs/1000;
        frames=maxGapNs=0;
        return result;
    }
}
