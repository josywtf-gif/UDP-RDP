package com.udprdp.codecprobe;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Single-factor diagnostic plan; never used by the production encoder. */
final class EncoderSweepPlan {
    static final int SLOT_SECONDS=60;
    static final String PREFIX="source-frame-sweep-";
    static final String VENDOR="vendor.qti-ext-enc-";
    static final class Stage {
        final String label,key,enableKey;
        final int value;
        final boolean runtime;
        Stage(String label,String key,int value,String enableKey,boolean runtime){
            this.label=label;this.key=key;this.value=value;this.enableKey=enableKey;this.runtime=runtime;
        }
        boolean baseline(){return key==null;}
    }
    private static final Stage BASE=new Stage("DEFAULT",null,0,null,false);
    private static final List<Stage> STAGES=build();
    private static List<Stage> build(){
        List<Stage> v=new ArrayList<>();
        for(int x:new int[]{50,100,150,200})v.add(new Stage("VBV-"+x,VENDOR+"vbvdelay.value",x,null,false));
        for(int x:new int[]{10,12,15})v.add(new Stage("PEAK-"+x+"Mbps",VENDOR+"peak-bitrate.value",x*1000000,null,false));
        for(int x:new int[]{0,10,20})v.add(new Stage("BOOST-"+x,VENDOR+"bitrate-boost-margin.value",x,null,false));
        for(int x:new int[]{0,1})v.add(new Stage("CONTENT-"+x,VENDOR+"content-adaptive-mode.value",x,null,false));
        for(int x:new int[]{26,32,38})v.add(new Stage("INITIAL-PQP-"+x,VENDOR+"initial-qp.qp-p",x,VENDOR+"initial-qp.qp-p-enable",false));
        for(int x:new int[]{28,34,40})v.add(new Stage("FRAME-QP-"+x,VENDOR+"frame-qp.value",x,VENDOR+"frame-qp.qpEnable",true));
        List<Stage> result=new ArrayList<>();
        result.add(BASE);result.addAll(v.subList(0,9));result.add(BASE);result.addAll(v.subList(9,18));
        Collections.reverse(v);
        result.addAll(v.subList(0,9));result.add(BASE);result.addAll(v.subList(9,18));result.add(BASE);
        return Collections.unmodifiableList(result);
    }
    static int count(){return STAGES.size();}
    static int seconds(){return count()*SLOT_SECONDS;}
    static Stage at(int index){return STAGES.get(index);}
    // Only delete obsolete reports from this specific experiment family.
    static boolean isSweepReport(String name){return name.matches("source-(?:vbv10|frame-sweep)-[0-9]+\\.txt");}
    static void pruneOld(File directory,File current) throws IOException {
        File[] files=directory.listFiles();
        if(files==null)throw new IOException("Cannot list report directory");
        for(File f:files)if(f.isFile()&&!f.equals(current)&&isSweepReport(f.getName())&&!f.delete())
            throw new IOException("Cannot delete obsolete sweep report "+f.getName());
    }
    static File latestReport(File directory){
        File[] files=directory.listFiles(f->f.isFile()&&f.getName().endsWith(".txt"));
        File newest=null;
        if(files!=null)for(File f:files)if(newest==null||f.lastModified()>newest.lastModified()||
            (f.lastModified()==newest.lastModified()&&f.getName().compareTo(newest.getName())>0))newest=f;
        return newest;
    }
}
