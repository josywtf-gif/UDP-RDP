package com.udprdp.codecprobe;
public final class SourceGameClockTest {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        SourceGameClock.reset();SourceGameClock.frame(1_000_000L);
        check(SourceGameClock.drain(1000).contains("sceneFrames=0 "));
        SourceGameClock.begin(1000);
        check(SourceGameClock.remainingMs(999)==5760000);
        check(SourceGameClock.remainingMs(61000)==5700000);
        check(SourceGameClock.remainingMs(5761000)==0);
        check(SourceGameClock.remainingMs(6001000)==0);
        check(SourceGameClock.phaseMs(999)==0);
        check(SourceGameClock.phaseMs(11000)==10000);
        check(SourceGameClock.phaseMs(101000)==10000);
        check(SourceGameClock.phaseMs(91000)==0);
        SourceGameClock.frame(1_000_000L);SourceGameClock.frame(21_000_000L);
        check(SourceGameClock.drain(1000).equals("sceneFrames=2 sceneSubmitFps=2.0 sceneMaxSubmitGapUs=20000"));
        check(SourceGameClock.lastFps==2.0&&SourceGameClock.lastGapUs==20000);
        SourceGameClock.frame(41_000_000L);
        check(SourceGameClock.drain(1000).endsWith("sceneMaxSubmitGapUs=20000"));
        SourceGameClock.reset();check(SourceGameClock.phaseMs(100000)==0);
        System.out.println("SourceGameClockTest PASS");
    }
}
