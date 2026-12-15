package com.udprdp.codecprobe;
final class LtrProbePlan {
    enum Command { MARK, USE }
    static final int MARK=30, FIRST_MISSING=60, USE=90, GAP_COUNT=USE-FIRST_MISSING;
    static Command command(int index) { return index==MARK?Command.MARK:index==USE?Command.USE:null; }
    static boolean omit(int index) { return index>=FIRST_MISSING&&index<USE; }
    static long ptsUs(int index) { return index*1000000L/60; }
}
