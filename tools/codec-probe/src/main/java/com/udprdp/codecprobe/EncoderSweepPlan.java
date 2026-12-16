package com.udprdp.codecprobe;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;

/** Single-factor diagnostic plan; never used by the production encoder. */
final class EncoderSweepPlan {
    static final int SLOT_SECONDS=60;
    static final String PREFIX="source-frame-qp-";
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
        Stage value=new Stage("QP40-VALUE",VENDOR+"frame-qp.value",40,null,true);
        Stage enable=new Stage("QP40-ENABLE",VENDOR+"frame-qp.value",40,VENDOR+"frame-qp.qpEnable",true);
        return Collections.unmodifiableList(java.util.Arrays.asList(BASE,value,enable,enable,value,BASE));
    }
    static int count(){return STAGES.size();}
    static int seconds(){return count()*SLOT_SECONDS;}
    static Stage at(int index){return STAGES.get(index);}
    // Only delete obsolete reports from this specific experiment family.
    static boolean isSweepReport(String name){return name.matches("source-(?:vbv10|frame-sweep|frame-qp)-[0-9]+\\.txt");}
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
