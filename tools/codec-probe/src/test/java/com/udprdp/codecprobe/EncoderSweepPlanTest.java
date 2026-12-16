package com.udprdp.codecprobe;
import java.io.*;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
public final class EncoderSweepPlanTest {
    private static void check(boolean yes){if(!yes)throw new AssertionError();}
    private static void has(String s,String v){if(!s.contains(v))throw new AssertionError("Missing "+v+" in "+s);}
    private static final long ORIGIN=1_000_000_000L;
    private static long at(int ms){return ORIGIN+ms*1000L;}
    private static void scene(){
        EncoderSweepPlan.Scene s=EncoderSweepPlan.begin(ORIGIN);
        int[] holds={0,250,500,1000,2000,5000,10000};
        int cut=12000;
        for(int i=0;i<holds.length;i++){
            int length=holds[i];
            cut+=length;
            check(EncoderSweepPlan.cutMs(i)==cut&&EncoderSweepPlan.holdMs(i)==length);
            if(i!=0){
                check(EncoderSweepPlan.renderMs(at(cut-length-1))==23999);
                check(EncoderSweepPlan.renderMs(at(cut-length))==10000);
                check(s.holdStart.get(i)==at(cut-length));
            }
            check(EncoderSweepPlan.renderMs(at(cut-1))<20000);
            check(EncoderSweepPlan.renderMs(at(cut))==20000);
            check(EncoderSweepPlan.renderMs(at(cut+50))==20050);
            check(s.cityStart.get(i)==at(cut));
            cut+=4000;
        }
        check(cut==58750&&EncoderSweepPlan.renderMs(at(59999))==25249);
        EncoderSweepPlan.end();check(EncoderSweepPlan.renderMs(at(12000))==0);
    }
    private static void trace(){
        EncoderSweepPlan.Scene s=EncoderSweepPlan.begin(ORIGIN);
        EncoderSweepPlan.Trace t=new EncoderSweepPlan.Trace();
        StringWriter log=new StringWriter();
        PrintWriter writer=new PrintWriter(log);
        t.add(at(1),at(4),800000,1,1,true); // warmup
        t.add(at(11000),at(11007),150,31,2,false);
        for(int i=0;i<EncoderSweepPlan.cuts();i++){
            int cut=EncoderSweepPlan.cutMs(i);
            if(i>0)s.phase(at(cut-EncoderSweepPlan.holdMs(i)));
            s.phase(at(cut));
            for(int f=0;f<60;f++){
                int ms=cut+f*16;
                t.add(at(ms),at(ms+15),100,29,2,false);
            }
        }
        String report=t.report(s,EncoderSweepPlan.at(1),2,true,writer);
        has(t.report(s,EncoderSweepPlan.at(1),2,false,writer),"sizeResult=INCOMPLETE");
        has(report,"sampledCuts=7/7");has(report,"peakKeyBytes=0");has(report,"peakNonKey32ms=300");
        has(report,"sizeResult=NO_SPIKE_OBSERVED");has(report,"pBelowRequested=0");
        has(log.toString(),"holdMs=10000");has(log.toString(),"peakPicture=2");
        t.add(at(56780),at(56790),700000,1,1,true);
        has(t.report(s,EncoderSweepPlan.at(1),2,true,writer),"sizeResult=LARGE_KEY");
        t.add(at(56800),at(56810),131072,1,2,false);
        t.add(at(56820),at(56826),702897,-1,0,false);
        report=t.report(s,EncoderSweepPlan.at(1),2,true,writer);
        has(report,"sizeResult=SPIKES");has(report,"peakNonKey32ms=833969");
        has(report,"pBelowRequested=1");has(report,"floorEvidence=BELOW_REQUEST");has(report,"nonKeyGe128KiB=2");
        t.add(0,at(56831),7000,-1,0,false);
        has(t.report(s,EncoderSweepPlan.at(1),2,true,writer),"sizeResult=INCOMPLETE");
        for(int i=0;i<4500;i++)t.add(at(58000),at(58010),50,-1,0,false);
        check(t.n==4500&&t.overflow>0);
        t=new EncoderSweepPlan.Trace();
        report=t.report(s,EncoderSweepPlan.at(1),2,true,writer);
        has(report,"sizeResult=INCOMPLETE");has(report,"floorEvidence=NO_P_QP");
        EncoderSweepPlan.end();
    }
    public static void main(String[] args) throws Exception {
        check(EncoderSweepPlan.count()==12&&EncoderSweepPlan.seconds()==720);
        Map<String,Integer> counts=new HashMap<>();
        for(int i=0;i<12;i++){
            EncoderSweepPlan.Stage s=EncoderSweepPlan.at(i);
            check(s==EncoderSweepPlan.at(11-i));
            counts.merge(s.label,1,Integer::sum);
            check(s.baseline()==(i==0||i==11));
            check(s.vbr==(i==5||i==6));
            if(s.key!=null)check(!s.vbr&&s.value>=24&&s.value<=32);
        }
        check(counts.size()==6);for(int c:counts.values())check(c==2);
        check(EncoderSweepPlan.at(1).key.equals("video-qp-p-min"));
        check(EncoderSweepPlan.at(3).key.equals(EncoderSweepPlan.QTI_P_MIN));
        check(EncoderSweepPlan.at(4).key.equals("video-qp-min"));
        scene();trace();
        File dir=Files.createTempDirectory("sweep-test").toFile();
        try{
            File old=new File(dir,"source-frame-qp-123.txt"),current=new File(dir,EncoderSweepPlan.PREFIX+"789.txt");
            check(old.createNewFile()&&current.createNewFile());
            check(current.setLastModified(20000)&&old.setLastModified(10000));
            check(EncoderSweepPlan.latestReport(dir).equals(current)&&old.exists());
        }finally{for(File f:dir.listFiles())f.delete();dir.delete();}
        System.out.println("EncoderSweepPlanTest PASS");
    }
}
