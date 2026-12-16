package com.udprdp.codecprobe;
public final class DiagnosticImpairment {
    static {System.loadLibrary("udprdp_native");}
    static native void setMode(int mode);
    static native long[] takeCounters();
    public static native void setPframeMode(int mode);
    public static native long[] takePframeTrace();
    static native void publishLocalSeries(int token,int before,int after,int count,int ttlMs);
    static native void clearLocalSeries();
    private DiagnosticImpairment(){}
}
