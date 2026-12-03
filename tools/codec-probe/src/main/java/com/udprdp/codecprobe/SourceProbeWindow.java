package com.udprdp.codecprobe;
import java.util.Arrays;

/** Diagnostic PTS age, bounded samples, one owner. Not pure hardware encoding latency. */
final class SourceProbeWindow {
    private final long[] ages=new long[1024];
    private int frames,valid,n,invalid,old,backwards,keys,partial;
    private long bytes,prevOut,prevPts,gap,ptsGap,max,keyMax,deltaMax,keyBytes;
    private long totalMs,totalFrames,totalBytes,totalOld,totalInvalid,totalBackwards,totalPartial,peakAge=-1,peakGap,peakPts;
    private int windows,over33,above65,below55;
    void partial(){partial++;}
    void observe(long now,long pts,int size,boolean key){
        frames++;bytes+=size;
        if(prevOut>0)gap=Math.max(gap,now-prevOut);
        prevOut=now;
        if(pts>0){if(prevPts>0){if(pts<=prevPts)backwards++;else ptsGap=Math.max(ptsGap,pts-prevPts);}prevPts=pts;}
        if(key){keys++;keyBytes=Math.max(keyBytes,size);}
        long age=now-pts;
        if(pts<=0||age<0||age>10000000){invalid++;return;}
        valid++;if(n<ages.length)ages[n++]=age;
        max=Math.max(max,age);if(age>=150000)old++;
        if(key)keyMax=Math.max(keyMax,age);else deltaMax=Math.max(deltaMax,age);
    }
    private long p(int percentile){return n==0?-1:ages[(int)Math.ceil(n*percentile/100.0)-1];}
    String snapshot(long now,long dt){
        Arrays.sort(ages,0,n);
        String s="dtMs="+dt+" frames="+frames+" validAge="+valid+" sampledAge="+n+" invalidAge="+invalid+
            " p50Us="+p(50)+" p95Us="+p(95)+" p99Us="+p(99)+" maxUs="+(valid>0?max:-1)+
            " old150ms="+old+" backwards="+backwards+" outputGapUs="+gap+" ptsGapUs="+ptsGap+
            " silenceUs="+(prevOut>0?Math.max(0,now-prevOut):-1)+" bytes="+bytes+" keyFrames="+keys+
            " maxKeyBytes="+keyBytes+" maxKeyAgeUs="+keyMax+" maxDeltaAgeUs="+deltaMax+" partialBuffers="+partial;
        totalMs+=dt;totalFrames+=frames;totalBytes+=bytes;totalOld+=old;totalInvalid+=invalid;
        totalBackwards+=backwards;totalPartial+=partial;
        if(valid>0)peakAge=Math.max(peakAge,max);
        peakGap=Math.max(peakGap,gap);peakPts=Math.max(peakPts,ptsGap);
        if(dt>=500){windows++;if(gap>33333)over33++;if(frames*1000L>65L*dt)above65++;if(frames*1000L<55L*dt)below55++;}
        frames=valid=n=invalid=old=backwards=keys=partial=0;bytes=gap=ptsGap=max=keyMax=deltaMax=keyBytes=0;
        return s;
    }
    String summary(){
        return "measuredMs="+totalMs+" frames="+totalFrames+" fps="+(totalMs>0?1000.0*totalFrames/totalMs:0)+
            " bytes="+totalBytes+" maxUs="+peakAge+" outputGapUs="+peakGap+" ptsGapUs="+peakPts+
            " old150ms="+totalOld+" invalidAge="+totalInvalid+" backwards="+totalBackwards+" partialBuffers="+totalPartial+
            " windows="+windows+" gapOver33msWindows="+over33+" fpsAbove65Windows="+above65+" fpsBelow55Windows="+below55;
    }
}
