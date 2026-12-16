package com.udprdp.codecprobe;
final class DiagnosticImpairment {
    static {System.loadLibrary("udprdp_native");}
    static native void setMode(int mode);
    static native long[] takeCounters();
    private DiagnosticImpairment(){}
}
