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
        check(LinkedProbePlan.PFRAME_MS==1800000&&LinkedProbePlan.PFRAME_COUNT==30);
        check(LinkedProbePlan.pframeIndex(59999)==0&&LinkedProbePlan.pframeIndex(60000)==1&&LinkedProbePlan.pframeIndex(1800000)==30);
        for(int pass=0;pass<5;pass++){
            boolean[] seen=new boolean[6];
            for(int i=0;i<6;i++){int mode=LinkedProbePlan.pframeMode(pass*6+i);check(mode>=0&&mode<6&&!seen[mode]);seen[mode]=true;}
        }
        LinkedProbePlan.Stage p=LinkedProbePlan.pframeStage();
        check(p.mime.equals(LinkedProbePlan.AVC)&&p.edge==1080&&p.fps==60&&p.mbps==10&&p.idr==-1&&p.cbr&&p.cap==70&&p.rate==90);
        check(LinkedProbePlan.OR_COUNT==6&&LinkedProbePlan.OR_MS==360000);
        int[] rates={90,60,60,90,90,60};
        for(int i=0;i<rates.length;i++){
            LinkedProbePlan.Stage o=LinkedProbePlan.orStage(i);
            check(o.rate==rates[i]&&o.cap==p.cap&&o.mime.equals(p.mime)&&o.edge==p.edge&&o.fps==p.fps&&o.mbps==p.mbps&&o.idr==p.idr&&o.cbr==p.cbr&&o.audio==p.audio&&o.async==p.async&&o.headroom==p.headroom&&o.vendor==p.vendor&&o.stdLL==p.stdLL&&o.latency==p.latency&&o.priority==p.priority&&o.qp==p.qp&&o.tvLow==p.tvLow&&o.tvSurface==p.tvSurface&&o.tvBalanced==p.tvBalanced);
            check(LinkedProbePlan.orNext(i,0)==i&&LinkedProbePlan.orNext(i,59999)==i&&LinkedProbePlan.orNext(i,60000)==i+1);
            check(LinkedProbePlan.orElapsed(i,-1)==i*60000L&&LinkedProbePlan.orElapsed(i,65000)==(i+1)*60000L);
        }
        check(LinkedProbePlan.LTR_COUNT==12&&LinkedProbePlan.LTR_MS==720000);
        String[] labels={"LTR_BASE","LTR_FAST","LTR_FAST_CAM2","LTR_FAST_CAM3"};
        int[] order={0,1,2,3,3,2,1,0,1,3,0,2};
        for(int pass=0;pass<3;pass++){
            boolean[] seen=new boolean[4];
            for(int j=0;j<4;j++){
                int i=pass*4+j,mode=order[i];check(!seen[mode]);seen[mode]=true;
                LinkedProbePlan.Stage s=LinkedProbePlan.ltrStage(i);
                check(LinkedProbePlan.multiLtr(i)&&s.rate==90&&s.cap==70&&s.mbps==10&&s.cbr&&s.idr==-1);
                check(s.id.equals(labels[mode])&&LinkedProbePlan.fastLtr(i)==(mode!=0));
                check(LinkedProbePlan.camValue(i)==(mode>=2?mode:-1));
            }
        }
        check(LinkedProbePlan.exactSeries(2,100,109,8,1000,2,100,109,8,1119));
        check(!LinkedProbePlan.exactSeries(2,100,109,8,1000,2,100,109,8,1120));
        check(!LinkedProbePlan.exactSeries(2,100,109,8,1000,3,100,109,8,1001));
        check(!LinkedProbePlan.exactSeries(2,100,109,8,1000,2,101,109,8,1001));
        check(!LinkedProbePlan.exactSeries(2,100,109,8,1000,2,100,109,7,1001));
        check(!LinkedProbePlan.exactSeries(2,100,110,8,1000,2,100,110,8,1001));
        System.out.println("LinkedProbePlanTest PASS");
    }
}
