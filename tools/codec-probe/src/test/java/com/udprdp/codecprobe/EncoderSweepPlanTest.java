package com.udprdp.codecprobe;
import java.io.File;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
public final class EncoderSweepPlanTest {
    private static void check(boolean yes){if(!yes)throw new AssertionError();}
    public static void main(String[] args) throws Exception {
        check(EncoderSweepPlan.count()==6&&EncoderSweepPlan.seconds()==360);
        Map<String,Integer> counts=new HashMap<>();
        for(int i=0;i<6;i++){
            EncoderSweepPlan.Stage s=EncoderSweepPlan.at(i);
            check(s.label.equals(EncoderSweepPlan.at(5-i).label));
            counts.merge(s.label,1,Integer::sum);
            check(s.baseline()==(i==0||i==5));
            if(!s.baseline()){
                check(s.key.equals(EncoderSweepPlan.VENDOR+"frame-qp.value")&&s.value==40);
                check((s.enableKey!=null)==s.label.equals("QP40-ENABLE"));
                if(s.enableKey!=null)check(s.enableKey.equals(EncoderSweepPlan.VENDOR+"frame-qp.qpEnable"));
            }
            check(s.runtime==!s.baseline());
        }
        check(counts.size()==3&&counts.get("DEFAULT")==2);
        for(Map.Entry<String,Integer> e:counts.entrySet())if(!e.getKey().equals("DEFAULT"))check(e.getValue()==2);
        check(EncoderSweepPlan.isSweepReport("source-frame-qp-42.txt"));
        File dir=Files.createTempDirectory("sweep-test").toFile();
        try{
            File old=new File(dir,"source-vbv10-123.txt"), previous=new File(dir,"source-frame-sweep-456.txt"),
                current=new File(dir,"source-frame-qp-789.txt"), other=new File(dir,"source-qualcomm60-extreme-1.txt"),
                discovery=new File(dir,"frame-control-1.txt");
            for(File f:new File[]{old,previous,current,other,discovery})check(f.createNewFile());
            check(current.setLastModified(20000));for(File f:new File[]{old,previous,other,discovery})check(f.setLastModified(10000));
            EncoderSweepPlan.pruneOld(dir,current);
            check(!old.exists()&&!previous.exists()&&current.exists()&&other.exists()&&discovery.exists());
            check(EncoderSweepPlan.latestReport(dir).equals(current));
        }finally{for(File f:dir.listFiles())f.delete();dir.delete();}
        System.out.println("EncoderSweepPlanTest PASS");
    }
}
