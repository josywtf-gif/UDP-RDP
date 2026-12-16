package com.udprdp.codecprobe;
/** Fixed 30-minute external baseline and 60-minute local screening; no auto-tuning. */
final class LinkedProbePlan {
    static final int SLOT_MS=90000, LOCAL_SLOT_MS=70000, WARMUP_MS=10000;
    static final int ISOLATION_COUNT=4, ISOLATION_SLOT_MS=95000, ISOLATION_MS=ISOLATION_COUNT*ISOLATION_SLOT_MS;
    static final String AVC="video/avc", HEVC="video/hevc";
    static final class Stage {
        final String id,mime;
        final int edge,fps,mbps,idr;
        final boolean async,headroom,cbr,audio,tvLow,tvSurface,tvBalanced;
        final int cap,rate;
        final boolean vendor,stdLL,latency,priority,qp;
        Stage(String id,String mime,int edge,int fps,int mbps,int idr,boolean async,boolean headroom,boolean cbr,boolean audio,boolean tvLow,boolean tvSurface,boolean tvBalanced){
            this(id,mime,edge,fps,mbps,idr,async,headroom,cbr,audio,tvLow,tvSurface,tvBalanced,0,0,true,true,true,true,true);
        }
        Stage(String id,String mime,int edge,int fps,int mbps,int idr,boolean async,boolean headroom,boolean cbr,boolean audio,boolean tvLow,boolean tvSurface,boolean tvBalanced,int cap,int rate,boolean vendor,boolean stdLL,boolean latency,boolean priority,boolean qp){
            this.cap=cap;this.rate=rate;this.vendor=vendor;this.stdLL=stdLL;this.latency=latency;this.priority=priority;this.qp=qp;
            this.id=id;this.mime=mime;this.edge=edge;this.fps=fps;this.mbps=mbps;this.idr=idr;this.async=async;this.headroom=headroom;this.cbr=cbr;this.audio=audio;this.tvLow=tvLow;this.tvSurface=tvSurface;this.tvBalanced=tvBalanced;
        }
    }
    private static Stage normal(String id,String mime,int edge,int fps,int mbps,int idr){return new Stage(id,mime,edge,fps,mbps,idr,true,false,true,true,true,true,false);}
    private static Stage ref(){return normal("REF_AVC1080_60_12",AVC,1080,60,12,10);}
    private static Stage tune(String id,int cap,int rate,boolean vendor,boolean stdLL,boolean latency,boolean priority,boolean qp){return new Stage(id,AVC,1080,60,12,10,true,false,true,true,true,true,false,cap,rate,vendor,stdLL,latency,priority,qp);}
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
        new Stage("AUDIO_OFF",AVC,1080,60,12,10,true,false,true,false,true,true,false),ref(),
        tune("CAP60",60,0,true,true,true,true,true),tune("CAP61",61,0,true,true,true,true,true),tune("CAP65",65,0,true,true,true,true,true),ref(),
        tune("CAP75",75,0,true,true,true,true,true),tune("RATE60",0,60,true,true,true,true,true),tune("VENDOR_LL_OFF",0,0,false,true,true,true,true),ref(),
        tune("STANDARD_LL_OFF",0,0,true,false,true,true,true),tune("LATENCY_HINT_OFF",0,0,true,true,false,true,true),tune("PRIORITY_HINT_OFF",0,0,true,true,true,false,true),ref(),
        tune("QP_GUARD_OFF",0,0,true,true,true,true,false),tune("CAP63",63,0,true,true,true,true,true),tune("CAP70_EXPLICIT",70,0,true,true,true,true,true),ref(),
        new Stage("DIRECT_RELEASE_REPEAT",AVC,1080,60,12,10,true,false,true,true,false,true,false),
        new Stage("AUDIO_OFF_REPEAT",AVC,1080,60,12,10,true,false,true,false,true,true,false),ref(),ref(),
        normal("RTP_DROP_DATA",AVC,1080,60,12,10),normal("RTP_DROP_AU",AVC,1080,60,12,10),
        normal("RTP_REORDER_BATCH",AVC,1080,60,12,10),normal("RTP_RX_STALL",AVC,1080,60,12,10),
        normal("TCP_LOCAL",AVC,1080,60,12,10),ref()
    };
    static final int PFRAME_COUNT=30, PFRAME_SLOT_MS=60000, PFRAME_MS=PFRAME_COUNT*PFRAME_SLOT_MS;
    // Five balanced passes. Every mode sees the same one-minute cut scene.
    private static final int[][] PFRAME_ORDERS={{0,1,2,3,4,5},{5,4,3,2,1,0},{2,5,0,4,1,3},{3,0,4,1,5,2},{1,4,2,5,3,0}};
    private static final String[] PFRAME_LABELS={"AUTO","BATCH2","BATCH8","DEADLINE_RATE","STRICT_WAKE","FEC2_CLEAN"};
    static int pframeMode(int index){return PFRAME_ORDERS[index/6][index%6];}
    static String pframeName(int index){return PFRAME_LABELS[pframeMode(index)];}
    static int pframeIndex(long elapsed){return (int)Math.min(PFRAME_COUNT,Math.max(0,elapsed)/PFRAME_SLOT_MS);}
    static final int OR_COUNT=6, OR_SLOT_MS=60000, OR_MS=OR_COUNT*OR_SLOT_MS;
    private static final int[] OR_ORDER={90,60,60,90,90,60};
    // Three balanced passes: FAST control, early USE, early USE with same-slot reuse, and independent backlog deadline.
    static final int LTR_COUNT=12, LTR_MS=LTR_COUNT*OR_SLOT_MS;
    private static final int[] LTR_ORDER={0,1,2,3,3,2,1,0,1,3,0,2};
    private static final String[] LTR_LABELS={"LTR_FAST","LTR_EARLY","LTR_EARLY_REPEAT","LTR_FAST_TAIL30"};
    static boolean multiLtr(int index){return index>=0&&index<LTR_COUNT;}
    static boolean fastLtr(int index){return multiLtr(index);}
    static int ltrMode(int index){return LTR_ORDER[index];}
    static boolean early(int mode){return mode==1||mode==2;}
    // Snapshot of the existing AU FIFO, not the native datagram batch.
    // A conservative 256 KiB upper bound leaves room for 3/10 FEC, headers and setup.
    static int tailBudget(int mode,boolean clean,boolean key,int bytes,int tail,int originalUs){
        return mode==3&&clean&&!key&&tail>0&&bytes>=128*1024&&bytes<=256*1024&&originalUs>30000?30000:originalUs;
    }
    static Stage ltrStage(int index){return pframeStage(90,LTR_LABELS[LTR_ORDER[index]]);}
    // Loopback receipt: same generation, exact output-confirmed PTS, exact reset identity.
    // The test never treats a codec API return as decoder output.
    static final class LtrReceipt {
        private int generation=-1,mode=0;
        private long anchor=Long.MIN_VALUE,issuedAt=0,repairPts=Long.MIN_VALUE;
        synchronized void start(int g,int m){generation=g;mode=m;anchor=Long.MIN_VALUE;issuedAt=0;repairPts=Long.MIN_VALUE;}
        synchronized int mode(int g){return g==generation?mode:0;}
        synchronized void invalidate(int g){if(g==generation){anchor=Long.MIN_VALUE;issuedAt=0;repairPts=Long.MIN_VALUE;}}
        synchronized void anchor(int g,long pts){if(g==generation&&early(mode)&&pts>0){anchor=pts;issuedAt=0;repairPts=Long.MIN_VALUE;}}
        synchronized boolean ready(int g,long pts){return g==generation&&early(mode)&&pts>0&&pts==anchor;}
        synchronized boolean issue(int g,long pts,long at){
            if(!ready(g,pts)||at<=0||(issuedAt!=0&&repairPts==Long.MIN_VALUE)||at<=issuedAt)return false;
            issuedAt=at;repairPts=Long.MIN_VALUE;return true;
        }
        synchronized boolean authorized(int g,long pts,long at){return ready(g,pts)&&at>0&&at==issuedAt;}
        synchronized boolean complete(int g,long pts,long at,long repair){
            if(!authorized(g,pts,at)||repair<=pts||repairPts!=Long.MIN_VALUE)return false;
            repairPts=repair;return true;
        }
        synchronized boolean completed(int g,long pts,long at){return authorized(g,pts,at)&&repairPts!=Long.MIN_VALUE;}
    }
    static boolean exactSeries(int generation,int before,int after,int count,long resetAt,int rxGeneration,int previous,int successor,int lost,long now){
        return generation==rxGeneration && previous==before && successor==after && lost==count &&
            count>=2 && count<=9 && after-before==count+1 && now>=resetAt && now-resetAt<120;
    }
    static Stage pframeStage(){return pframeStage(90,"PFRAME");}
    static Stage orStage(int index){int rate=OR_ORDER[index];return pframeStage(rate,"OR"+rate);}
    private static Stage pframeStage(int rate,String id){return new Stage(id,AVC,1080,60,10,-1,true,false,true,true,true,true,false,70,rate,true,true,true,true,true);}
    // Each slot starts at decoder readiness, not at configure request.
    static int orNext(int index,long readyElapsed){return readyElapsed>=OR_SLOT_MS?index+1:index;}
    static long orElapsed(int index,long readyElapsed){return index*(long)OR_SLOT_MS+Math.min(OR_SLOT_MS,Math.max(0,readyElapsed));}
    static final int EXTERNAL_COUNT=20, COUNT=PLAN.length,TOTAL_MS=COUNT*LOCAL_SLOT_MS+ISOLATION_MS;
    static int count(boolean local){return local?COUNT:EXTERNAL_COUNT;}
    static int slotMs(boolean local){return local?LOCAL_SLOT_MS:SLOT_MS;}
    static int linkedMs(boolean local){return count(local)*slotMs(local);}
    static int totalMs(boolean local){return linkedMs(local)+(local?ISOLATION_MS:0);}
    static int impairment(int index){switch(at(index).id){case "RTP_DROP_DATA":return 1;case "RTP_DROP_AU":return 2;case "RTP_REORDER_BATCH":return 3;case "RTP_RX_STALL":return 4;default:return 0;}}
    static boolean tcp(int index){return at(index).id.equals("TCP_LOCAL");}
    static Stage at(int index){return PLAN[index];}
    static int indexAt(long elapsed,boolean local){return elapsed<0?0:(int)Math.min(count(local),elapsed/slotMs(local));}
    static String describe(int index){Stage s=at(index);return s.id+" mime="+s.mime+" edge="+s.edge+" fps="+s.fps+" mbps="+s.mbps+" idr="+s.idr+" async="+s.async+" headroom="+s.headroom+" cbr="+s.cbr+" audio="+s.audio+" tvLow="+s.tvLow+" tvSurface="+s.tvSurface+" tvBalanced="+s.tvBalanced+" capOverride="+s.cap+" rateOverride="+s.rate+" vendor="+s.vendor+" stdLL="+s.stdLL+" latencyHint="+s.latency+" priorityHint="+s.priority+" qpGuard="+s.qp;}
}
