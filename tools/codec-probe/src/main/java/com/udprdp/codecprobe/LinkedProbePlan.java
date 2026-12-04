package com.udprdp.codecprobe;
/** One fixed 30-minute sweep, no runtime auto-tuning. */
final class LinkedProbePlan {
    static final int SLOT_MS=90000, WARMUP_MS=10000;
    static final String AVC="video/avc", HEVC="video/hevc";
    static final class Stage {
        final String id,mime;
        final int edge,fps,mbps,idr;
        final boolean async,headroom,cbr,audio,tvLow,tvSurface,tvBalanced;
        Stage(String id,String mime,int edge,int fps,int mbps,int idr,boolean async,boolean headroom,boolean cbr,boolean audio,boolean tvLow,boolean tvSurface,boolean tvBalanced){
            this.id=id;this.mime=mime;this.edge=edge;this.fps=fps;this.mbps=mbps;this.idr=idr;this.async=async;this.headroom=headroom;this.cbr=cbr;this.audio=audio;this.tvLow=tvLow;this.tvSurface=tvSurface;this.tvBalanced=tvBalanced;
        }
    }
    private static Stage normal(String id,String mime,int edge,int fps,int mbps,int idr){return new Stage(id,mime,edge,fps,mbps,idr,true,false,true,true,true,true,false);}
    private static Stage ref(){return normal("REF_AVC1080_60_12",AVC,1080,60,12,10);}
    private static final Stage[] PLAN={
        ref(),new Stage("SYNC",AVC,1080,60,12,10,false,false,true,true,true,true,false),
        ref(),new Stage("RATE120_HINT",AVC,1080,60,12,10,true,true,true,true,true,true,false),ref(),
        normal("HEVC12",HEVC,1080,60,12,10),normal("HEVC16",HEVC,1080,60,16,10),
        normal("AVC720_8",AVC,720,60,8,10),normal("AVC1080_8",AVC,1080,60,8,10),
        normal("AVC1080_16",AVC,1080,60,16,10),normal("NATIVE30_16",AVC,0,30,16,10),
        normal("IDR5",AVC,1080,60,12,5),normal("IDR30",AVC,1080,60,12,30),
        new Stage("VBR",AVC,1080,60,12,10,true,false,false,true,true,true,false),ref(),
        new Stage("TV_LL_OFF",AVC,1080,60,12,10,true,false,true,true,false,true,false),
        new Stage("TV_BALANCED",AVC,1080,60,12,10,true,false,true,true,true,true,true),
        new Stage("TV_TEXTURE",AVC,1080,60,12,10,true,false,true,true,true,false,false),
        new Stage("AUDIO_OFF",AVC,1080,60,12,10,true,false,true,false,true,true,false),ref()
    };
    static final int COUNT=PLAN.length,TOTAL_MS=COUNT*SLOT_MS;
    static Stage at(int index){return PLAN[index];}
    static int indexAt(long elapsed){return elapsed<0?0:(int)Math.min(COUNT,elapsed/SLOT_MS);}
    static String describe(int index){Stage s=at(index);return s.id+" mime="+s.mime+" edge="+s.edge+" fps="+s.fps+" mbps="+s.mbps+" idr="+s.idr+" async="+s.async+" headroom="+s.headroom+" cbr="+s.cbr+" audio="+s.audio+" tvLow="+s.tvLow+" tvSurface="+s.tvSurface+" tvBalanced="+s.tvBalanced;}
}
