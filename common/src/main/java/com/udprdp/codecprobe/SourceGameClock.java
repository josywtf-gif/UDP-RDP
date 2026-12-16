package com.udprdp.codecprobe;

/** Shared monotonic per-stage clock and bounded counters; no worker or queue. */
public final class SourceGameClock {
    private static volatile long origin=-1,remaining=SourceProbeProfile.AUTO_SECONDS*1000L,duration;
    public static volatile String failure;
    static volatile String viewport="unavailable",renderer="unavailable";
    public static volatile int drawCalls,triangles;
    static volatile double lastFps;
    static volatile long lastGapUs;
    private static long frames,previousNs,maxGapNs;
    public static synchronized void reset(){origin=-1;remaining=SourceProbeProfile.AUTO_SECONDS*1000L;duration=0;failure=null;viewport=renderer="unavailable";drawCalls=triangles=0;lastFps=0;lastGapUs=0;frames=previousNs=maxGapNs=0;}
    static synchronized void begin(long now,int stage){origin=now;remaining=SourceProbeProfile.remainingMs(stage);duration=SourceProbeProfile.durationSeconds(stage)*1000L;frames=previousNs=maxGapNs=0;}
    public static synchronized void beginLinked(long now,long totalMs){origin=now;remaining=totalMs;duration=totalMs;frames=previousNs=maxGapNs=0;}
    static long remainingMs(long now){long start=origin;return start<0?remaining:Math.max(0,remaining-Math.min(duration,Math.max(0,now-start)));}
    static long phaseMs(long now){long start=origin;return start<0?0:Math.max(0,now-start)%(SourceProbeProfile.SLOT_SECONDS*1000L);}
    // VBV-only scene timing, elapsed milliseconds inside a 60-second slot.
    static int vbvPhase(long ms){return ms<10000?0:ms<20000?1:ms<30000?2:ms<40000?3:ms<50000?4:ms<55000?5:6;}
    static synchronized void frame(long nowNs){if(origin<0)return;if(previousNs>0)maxGapNs=Math.max(maxGapNs,nowNs-previousNs);previousNs=nowNs;frames++;}
    public static String description(){return "renderer="+renderer+" viewport="+viewport;}
    public static synchronized boolean hasFrames(){return frames>0;}
    public static synchronized String drain(long dtMs){double fps=dtMs>0?1000.0*frames/dtMs:0.0;if(dtMs>0){lastFps=fps;lastGapUs=maxGapNs/1000;}String result="sceneFrames="+frames+" sceneSubmitFps="+fps+" sceneMaxSubmitGapUs="+maxGapNs/1000;frames=maxGapNs=0;return result;}
}
