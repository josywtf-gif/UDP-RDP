package com.udprdp.codecprobe;

import java.io.File;
import java.util.concurrent.atomic.AtomicLongArray;

/** Isolated encoder probe. The control and all variants see the same seven cuts. */
final class EncoderSweepPlan {
    static final int SLOT_SECONDS=60;
    static final String PREFIX="source-p-min24-32-";
    static final class Stage {
        final String label,key;
        final int value,width,height,fps,bitrate,cap,rate;
        Stage(int width,int height,int fps,int mbps,boolean candidate){
            this.width=width;this.height=height;this.fps=fps;
            this.bitrate=mbps*1_000_000;this.cap=fps==30?31:70;this.rate=fps==30?45:90;
            this.key=candidate?"video-qp-p-min":null;this.value=candidate?24:0;
            this.label=height+"p"+fps+"_"+(candidate?"P_MIN24":"CBR_CONTROL");
        }
        boolean baseline(){return key==null;}
        int minimumCutFrames(){return (fps*3+3)/4;}
    }
    // Snapshot of the six default custom profiles from StreamQualityPreset and
    // FixedFpsPolicy. Exact A/B pairs; reverse the entire pass to balance drift.
    private static final int[][] PROFILES={
        {1280,720,30,4},{1280,720,60,6},{1920,1080,30,7},
        {1920,1080,60,10},{2560,1440,30,12},{2560,1440,60,18}
    };
    private static final Stage[] PASS=pass();
    private static Stage[] pass(){
        Stage[] stages=new Stage[PROFILES.length*2];
        for(int i=0;i<PROFILES.length;i++){
            int[] p=PROFILES[i];
            stages[2*i]=new Stage(p[0],p[1],p[2],p[3],false);
            stages[2*i+1]=new Stage(p[0],p[1],p[2],p[3],true);
        }
        return stages;
    }
    static int count(){return PASS.length*2;}
    static int seconds(){return count()*SLOT_SECONDS;}
    static Stage at(int index){return PASS[index<PASS.length?index:count()-1-index];}

    private static final int[] STATIC_MS={0,250,500,1000,2000,5000,10000};
    static int cuts(){return STATIC_MS.length;}
    static int holdMs(int i){return STATIC_MS[i];}
    static int cutMs(int i){
        int at=12000+i*4000;
        for(int j=0;j<=i;j++)at+=STATIC_MS[j];
        return at;
    }

    // One writer on the GL thread, one reader on the existing probe handler.
    // Time is relative to the same monotonic clock as the output PTS.
    static final class Scene {
        final long originUs;
        final AtomicLongArray holdStart=new AtomicLongArray(cuts()),cityStart=new AtomicLongArray(cuts());
        Scene(long originUs){this.originUs=originUs;}
        long phase(long nowUs){
            long ms=Math.max(0,nowUs-originUs)/1000;
            if(ms<cutMs(0))return ms*10000/cutMs(0);
            for(int i=cuts()-1;i>=0;i--){
                int cut=cutMs(i);
                if(ms>=cut){
                    if(cityStart.get(i)==0)cityStart.set(i,nowUs);
                    return 20000+Math.min(9999,ms-cut); // original city, camera and speed
                }
                if(ms>=cut-holdMs(i)){
                    if(holdStart.get(i)==0)holdStart.set(i,nowUs);
                    return 10000; // original static menu
                }
            }
            throw new AssertionError("unreachable scene time");
        }
    }
    private static volatile Scene current;
    static Scene begin(long nowUs){return current=new Scene(nowUs);}
    static void end(){current=null;}
    static long renderMs(long nowUs){Scene s=current;return s==null?0:s.phase(nowUs);}

    // One minute at CAP70 plus margin. No pixel data, formatting or I/O on callbacks.
    static final class Trace {
        private static final int CAPACITY=4500;
        final long[] pts=new long[CAPACITY],callback=new long[CAPACITY];
        final int[] bytes=new int[CAPACITY],qp=new int[CAPACITY],picture=new int[CAPACITY];
        final boolean[] key=new boolean[CAPACITY];
        int n,overflow;
        void add(long ptsUs,long callbackUs,int size,int avgQp,int type,boolean sync){
            if(n==CAPACITY){overflow++;return;}
            pts[n]=ptsUs;callback[n]=callbackUs;bytes[n]=size;qp[n]=avgQp;picture[n]=type;key[n]=sync;n++;
        }
        private boolean valid(int i){
            return pts[i]>0&&callback[i]>=pts[i]&&callback[i]-pts[i]<=10_000_000;
        }
        String report(Scene scene,Stage stage,int index,boolean finished,java.io.PrintWriter out){
            int invalid=0,backwards=0,large=0,peak=0,peakKey=0,knownP=0,below=0,unknown=0,measured=0;
            long max32=0,sum=0;
            int first=0;
            out.println("FRAME_COLUMNS index,ptsUs,callbackUs,bytes,qp,picture,key");
            for(int i=0;i<n;i++){
                out.println(i+","+pts[i]+","+callback[i]+","+bytes[i]+","+qp[i]+","+picture[i]+","+(key[i]?1:0));
                if(!valid(i)||pts[i]<scene.originUs-1_000_000L){invalid++;continue;}
                if(i>0&&pts[i]<=pts[i-1])backwards++;
                if(pts[i]<scene.originUs+10_000_000L)continue;
                measured++;
                if(key[i]){peakKey=Math.max(peakKey,bytes[i]);continue;}
                peak=Math.max(peak,bytes[i]);
                if(bytes[i]>=128*1024)large++;
                if(picture[i]==2&&qp[i]>=0&&qp[i]<=51){
                    knownP++;if(qp[i]<stage.value)below++;
                }else unknown++;
                // Sum non-key bytes arriving within a sliding 32 ms callback interval.
                sum+=bytes[i];
                while(first<i&&callback[i]-callback[first]>32000){
                    if(!key[first]&&valid(first)&&pts[first]>=scene.originUs+10_000_000L)sum-=bytes[first];
                    first++;
                }
                max32=Math.max(max32,sum);
            }
            int covered=0;
            for(int k=0;k<cuts();k++){
                long city=scene.cityStart.get(k),hold=scene.holdStart.get(k);
                int before=-1,after=-1,biggest=-1,frames=0,keys=0;
                long total=0;
                for(int i=0;city>0&&i<n;i++){
                    if(!valid(i))continue;
                    if(pts[i]<city){before=i;continue;}
                    if(pts[i]>=city+1_000_000L)continue;
                    if(after<0)after=i;
                    frames++;total+=bytes[i];
                    if(key[i])keys++;
                    else if(biggest<0||bytes[i]>bytes[biggest])biggest=i;
                }
                long held=city>0&&hold>0?city-hold:-1;
                boolean drawn=city>0&&(holdMs(k)==0||held>0&&Math.abs(held-holdMs(k)*1000L)<=50000);
                boolean sampled=drawn&&before>=0&&after>=0&&pts[after]-city<=100000&&frames>=stage.minimumCutFrames()&&biggest>=0;
                if(sampled)covered++;
                out.println("CUT stage="+index+" holdMs="+holdMs(k)+" holdDrawUs="+hold+" cityDrawUs="+city+
                    " actualHoldUs="+held+" sampled="+sampled+" before="+before+" after="+after+
                    " frames1s="+frames+" keys1s="+keys+" bytes1s="+total+" peakNonKeyIndex="+biggest+
                    " peakBytes="+(biggest<0?-1:bytes[biggest])+" peakQp="+(biggest<0?-1:qp[biggest])+
                    " peakPicture="+(biggest<0?-1:picture[biggest]));
            }
            String evidence=stage.value==0?"CONTROL":below>0?"BELOW_REQUEST":knownP==0?"NO_P_QP":"OBSERVED_ONLY";
            boolean complete=finished&&covered==cuts()&&overflow==0&&invalid==0&&backwards==0;
            return "BURST_SUMMARY stage="+index+" mode="+stage.label+" targetFps="+stage.fps+" targetBitrate="+stage.bitrate+" frames="+measured+" invalidPts="+invalid+
                " backwards="+backwards+" overflow="+overflow+" sampledCuts="+covered+"/"+cuts()+
                " peakNonKeyBytes="+peak+" nonKeyGe128KiB="+large+" peakKeyBytes="+peakKey+" peakNonKey32ms="+max32+
                " pWithQp="+knownP+" otherOrUnknown="+unknown+" pBelowRequested="+below+" floorEvidence="+evidence+
                " sizeResult="+(!complete?"INCOMPLETE":large>0?"SPIKES":peakKey>=128*1024?"LARGE_KEY":"NO_SPIKE_OBSERVED");
        }
    }

    static File latestReport(File directory){
        File[] files=directory.listFiles(f->f.isFile()&&f.getName().endsWith(".txt"));
        File newest=null;
        if(files!=null)for(File f:files)if(newest==null||f.lastModified()>newest.lastModified()||
            (f.lastModified()==newest.lastModified()&&f.getName().compareTo(newest.getName())>0))newest=f;
        return newest;
    }
}
