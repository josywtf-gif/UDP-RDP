package com.udprdp.codecprobe;
public final class LinkedProbePlanTest {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        check(LinkedProbePlan.COUNT==46&&LinkedProbePlan.TOTAL_MS==3600000&&LinkedProbePlan.ISOLATION_MS==380000&&LinkedProbePlan.linkedMs(true)==3220000);
        check(LinkedProbePlan.count(false)==20&&LinkedProbePlan.totalMs(false)==1800000&&LinkedProbePlan.count(true)==46);
        check(LinkedProbePlan.indexAt(-1,false)==0&&LinkedProbePlan.indexAt(89999,false)==0&&LinkedProbePlan.indexAt(90000,false)==1&&LinkedProbePlan.indexAt(1800000,false)==20);
        check(LinkedProbePlan.indexAt(69999,true)==0&&LinkedProbePlan.indexAt(70000,true)==1&&LinkedProbePlan.indexAt(3219999,true)==45&&LinkedProbePlan.indexAt(3220000,true)==46);
        for(int i=0;i<LinkedProbePlan.COUNT;i++){LinkedProbePlan.Stage s=LinkedProbePlan.at(i);check(s.fps==30||s.fps==60);check(s.mbps>=8&&s.mbps<=16);}
        for(int i:new int[]{0,2,4,14,19})check(LinkedProbePlan.at(i).id.equals("REF_AVC1080_60_12"));
        check(!LinkedProbePlan.at(1).async&&LinkedProbePlan.at(3).headroom);
        check(!LinkedProbePlan.at(13).cbr&&!LinkedProbePlan.at(15).tvLow&&LinkedProbePlan.at(16).tvBalanced&&!LinkedProbePlan.at(17).tvSurface&&!LinkedProbePlan.at(18).audio&&LinkedProbePlan.at(19).audio);
        check(LinkedProbePlan.at(20).cap==60&&LinkedProbePlan.at(21).cap==61&&LinkedProbePlan.at(22).cap==65&&LinkedProbePlan.at(24).cap==75);
        check(LinkedProbePlan.at(25).rate==60&&!LinkedProbePlan.at(26).vendor&&!LinkedProbePlan.at(28).stdLL&&!LinkedProbePlan.at(29).latency&&!LinkedProbePlan.at(30).priority&&!LinkedProbePlan.at(32).qp);
        check(LinkedProbePlan.at(33).cap==63&&LinkedProbePlan.at(34).cap==70&&!LinkedProbePlan.at(36).tvLow&&!LinkedProbePlan.at(37).audio);
        for(int i:new int[]{23,27,31,35,38,39})check(LinkedProbePlan.at(i).id.equals("REF_AVC1080_60_12")&&LinkedProbePlan.at(i).cap==0&&LinkedProbePlan.at(i).vendor);
        for(int i=40;i<44;i++)check(LinkedProbePlan.impairment(i)==i-39&&!LinkedProbePlan.tcp(i));
        check(LinkedProbePlan.tcp(44)&&LinkedProbePlan.impairment(44)==0&&LinkedProbePlan.at(45).id.equals("REF_AVC1080_60_12"));
        System.out.println("LinkedProbePlanTest PASS");
    }
}
