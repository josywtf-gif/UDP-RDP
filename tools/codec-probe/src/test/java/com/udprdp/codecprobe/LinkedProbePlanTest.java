package com.udprdp.codecprobe;
public final class LinkedProbePlanTest {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        check(LinkedProbePlan.COUNT==20&&LinkedProbePlan.TOTAL_MS==1800000);
        check(LinkedProbePlan.indexAt(-1)==0&&LinkedProbePlan.indexAt(89999)==0&&LinkedProbePlan.indexAt(90000)==1&&LinkedProbePlan.indexAt(1800000)==20);
        for(int i=0;i<20;i++){LinkedProbePlan.Stage s=LinkedProbePlan.at(i);check(s.fps==30||s.fps==60);check(s.mbps>=8&&s.mbps<=16);}
        for(int i:new int[]{0,2,4,14,19})check(LinkedProbePlan.at(i).id.equals("REF_AVC1080_60_12"));
        check(!LinkedProbePlan.at(1).async&&LinkedProbePlan.at(3).headroom);
        check(!LinkedProbePlan.at(13).cbr&&!LinkedProbePlan.at(15).tvLow&&LinkedProbePlan.at(16).tvBalanced&&!LinkedProbePlan.at(17).tvSurface&&!LinkedProbePlan.at(18).audio&&LinkedProbePlan.at(19).audio);
        System.out.println("LinkedProbePlanTest PASS");
    }
}
