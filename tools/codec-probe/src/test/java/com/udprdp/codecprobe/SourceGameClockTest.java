package com.udprdp.codecprobe;
public final class SourceGameClockTest {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        SourceGameClock.reset();SourceGameClock.frame(1_000_000L);
        check(SourceGameClock.drain(1000).contains("sceneFrames=0 "));
        SourceGameClock.begin(1000,0);
        check(SourceGameClock.remainingMs(999)==2820000);
        check(SourceGameClock.remainingMs(61000)==2760000);
        check(SourceGameClock.remainingMs(100000)==2760000);
        check(SourceGameClock.phaseMs(999)==0&&SourceGameClock.phaseMs(11000)==10000&&SourceGameClock.phaseMs(71000)==10000);
        SourceGameClock.begin(200000,44);
        check(SourceGameClock.remainingMs(200000)==180000&&SourceGameClock.remainingMs(380000)==0);
        SourceGameClock.frame(1_000_000L);SourceGameClock.frame(21_000_000L);
        check(SourceGameClock.drain(1000).equals("sceneFrames=2 sceneSubmitFps=2.0 sceneMaxSubmitGapUs=20000"));
        SourceGameClock.frame(41_000_000L);
        check(SourceGameClock.drain(1000).endsWith("sceneMaxSubmitGapUs=20000"));
        SourceGameClock.reset();check(SourceGameClock.phaseMs(100000)==0);
        long[] edges={0,9999,10000,19999,20000,29999,30000,39999,40000,49999,50000,54999,55000,59999};
        for(int i=0;i<edges.length;i++)check(SourceGameClock.vbvPhase(edges[i])==i/2);
        System.out.println("SourceGameClockTest PASS");
    }
}
