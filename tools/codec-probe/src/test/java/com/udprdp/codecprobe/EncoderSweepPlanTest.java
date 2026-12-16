package com.udprdp.codecprobe;
import java.io.File;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
public final class EncoderSweepPlanTest {
    private static void check(boolean yes){if(!yes)throw new AssertionError();}
    public static void main(String[] args) throws Exception {
        check(EncoderSweepPlan.count()==40&&EncoderSweepPlan.seconds()==2400);
        Map<String,Integer> counts=new HashMap<>();
        for(int i=0;i<40;i++){
            EncoderSweepPlan.Stage s=EncoderSweepPlan.at(i);
            check(s.label.equals(EncoderSweepPlan.at(39-i).label));
            counts.merge(s.label,1,Integer::sum);
            check(s.baseline()==(i==0||i==10||i==29||i==39));
            if(!s.baseline()){check(s.key.startsWith(EncoderSweepPlan.VENDOR));check(s.value>=0);}
            check(s.runtime==s.label.startsWith("FRAME-QP-"));
        }
        check(counts.size()==19&&counts.get("DEFAULT")==4);
        for(Map.Entry<String,Integer> e:counts.entrySet())if(!e.getKey().equals("DEFAULT"))check(e.getValue()==2);
        File dir=Files.createTempDirectory("sweep-test").toFile();
        try{
            File old=new File(dir,"source-vbv10-123.txt"), previous=new File(dir,"source-frame-sweep-456.txt"),
                current=new File(dir,"source-frame-sweep-789.txt"), other=new File(dir,"source-qualcomm60-extreme-1.txt"),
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
