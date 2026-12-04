package com.udprdp.codecprobe;
import java.util.Arrays;

/** Diagnostic PTS age, bounded samples, one owner. Not pure hardware encoding latency. */
final class SourceProbeWindow {
    private final long[] ages=new long[1024];
    private final long[] ageHistogram=new long[1002];
    private long ageCount;
    private int frames,valid,n,invalid,old,backwards,keys,partial;
    private long bytes,prevOut,prevPts,gap,ptsGap,max,keyMax,deltaMax,keyBytes;
    private long totalMs,totalFrames,totalBytes,totalOld,totalInvalid,totalBackwards,totalPartial,peakAge=-1,peakGap,peakPts;
    private int windows,over33,above65,below55;
    private int gap33,gap50,gap100,pts33,pts50,pts100;
    private long totalGap33,totalGap50,totalGap100,totalPts33,totalPts50,totalPts100,peakSilence;
    private int emptyWindows;
    private final int targetFps;
    private final long[] ptsCadence=new long[4],outCadence=new long[4],totalPtsCadence=new long[4],totalOutCadence=new long[4];
    private long ptsDeviation,outDeviation,totalPtsDeviation,totalOutDeviation;
    private int fpsOutsideTarget,totalOutsideTarget;
    SourceProbeWindow(){this(60);}
    SourceProbeWindow(int targetFps){this.targetFps=targetFps;}
    private long cadence(long interval,long[] bins){
        if(targetFps<=0||interval<=0)return 0;
        double ratio=interval*targetFps/1000000.0;
        bins[ratio<0.75?0:ratio<=1.25?1:ratio<=1.5?2:3]++;
        return Math.abs(interval-Math.round(1000000.0/targetFps));
    }
    private static String bins(long[] a){return a[0]+"/"+a[1]+"/"+a[2]+"/"+a[3];}
    private static double mean(long sum,long[] a){long n=a[0]+a[1]+a[2]+a[3];return n==0?-1:sum/(double)n;}
    double lastFps,lastMbps;
    long lastP95Us=-1,lastP99Us=-1,lastGapUs;
    void partial(){partial++;}
    void observe(long now,long pts,int size,boolean key){
        frames++;bytes+=size;
        if(prevOut>0){
            long d=now-prevOut;gap=Math.max(gap,d);outDeviation+=cadence(d,outCadence);
            if(d>33333)gap33++;if(d>50000)gap50++;if(d>100000)gap100++;
        }
        prevOut=now;
        if(pts>0){if(prevPts>0){if(pts<=prevPts)backwards++;else{
            long d=pts-prevPts;ptsGap=Math.max(ptsGap,d);ptsDeviation+=cadence(d,ptsCadence);
            if(d>33333)pts33++;if(d>50000)pts50++;if(d>100000)pts100++;
        }}prevPts=pts;}
        if(key){keys++;keyBytes=Math.max(keyBytes,size);}
        long age=now-pts;
        if(pts<=0||age<0||age>10000000){invalid++;return;}
        valid++;if(n<ages.length)ages[n++]=age;
        ageHistogram[(int)Math.min(1001,(age+999)/1000)]++;ageCount++;
        max=Math.max(max,age);if(age>=150000)old++;
        if(key)keyMax=Math.max(keyMax,age);else deltaMax=Math.max(deltaMax,age);
    }
    private long p(int percentile){return n==0?-1:ages[(int)Math.ceil(n*percentile/100.0)-1];}
    String snapshot(long now,long dt){
        Arrays.sort(ages,0,n);
        lastFps=dt>0?1000.0*frames/dt:0;lastMbps=dt>0?bytes*0.008/dt:0;
        lastP95Us=p(95);lastP99Us=p(99);lastGapUs=gap;
        long silence=prevOut>0?Math.max(0,now-prevOut):-1;
        fpsOutsideTarget=dt>=500&&targetFps>0&&Math.abs(lastFps-targetFps)>1.0?1:0;
        String s="dtMs="+dt+" frames="+frames+" validAge="+valid+" sampledAge="+n+" invalidAge="+invalid+
            " p50Us="+p(50)+" p95Us="+p(95)+" p99Us="+p(99)+" maxUs="+(valid>0?max:-1)+
            " old150ms="+old+" backwards="+backwards+" outputGapUs="+gap+" ptsGapUs="+ptsGap+
            " silenceUs="+silence+" bytes="+bytes+" payloadMbps="+(dt>0?bytes*0.008/dt:0)+" outputGapCounts33_50_100="+gap33+"/"+gap50+"/"+gap100+" ptsGapCounts33_50_100="+pts33+"/"+pts50+"/"+pts100+" keyFrames="+keys+
            " maxKeyBytes="+keyBytes+" maxKeyAgeUs="+keyMax+" maxDeltaAgeUs="+deltaMax+" partialBuffers="+partial+
            " cadenceTargetFps="+targetFps+" ptsCadenceBins="+bins(ptsCadence)+" outCadenceBins="+bins(outCadence)+
            " ptsMeanAbsDeviationUs="+mean(ptsDeviation,ptsCadence)+" outMeanAbsDeviationUs="+mean(outDeviation,outCadence)+" fpsOutsideTarget1="+fpsOutsideTarget;
        for(int i=0;i<4;i++){totalPtsCadence[i]+=ptsCadence[i];totalOutCadence[i]+=outCadence[i];ptsCadence[i]=outCadence[i]=0;}
        totalPtsDeviation+=ptsDeviation;totalOutDeviation+=outDeviation;ptsDeviation=outDeviation=0;totalOutsideTarget+=fpsOutsideTarget;
        totalMs+=dt;totalFrames+=frames;totalBytes+=bytes;totalOld+=old;totalInvalid+=invalid;
        totalBackwards+=backwards;totalPartial+=partial;
        if(valid>0)peakAge=Math.max(peakAge,max);
        peakGap=Math.max(peakGap,gap);peakPts=Math.max(peakPts,ptsGap);
        totalGap33+=gap33;totalGap50+=gap50;totalGap100+=gap100;totalPts33+=pts33;totalPts50+=pts50;totalPts100+=pts100;
        peakSilence=Math.max(peakSilence,silence);
        gap33=gap50=gap100=pts33=pts50=pts100=0;
        if(dt>=500){windows++;if(frames==0)emptyWindows++;if(gap>33333)over33++;if(frames*1000L>65L*dt)above65++;if(frames*1000L<55L*dt)below55++;}
        frames=valid=n=invalid=old=backwards=keys=partial=0;bytes=gap=ptsGap=max=keyMax=deltaMax=keyBytes=0;
        return s;
    }
    private long stageAgeUpperMs(int percentile){
        if(ageCount==0)return -1;
        long rank=(ageCount*percentile+99)/100,seen=0;
        for(int i=0;i<ageHistogram.length;i++){seen+=ageHistogram[i];if(seen>=rank)return i;}
        return -1;
    }
    String summary(){
        return "measuredMs="+totalMs+" frames="+totalFrames+" fps="+(totalMs>0?1000.0*totalFrames/totalMs:0)+
            " bytes="+totalBytes+" maxUs="+peakAge+" outputGapUs="+peakGap+" ptsGapUs="+peakPts+
            " old150ms="+totalOld+" invalidAge="+totalInvalid+" backwards="+totalBackwards+" partialBuffers="+totalPartial+
            " windows="+windows+" gapOver33msWindows="+over33+" fpsAbove65Windows="+above65+" fpsBelow55Windows="+below55+
            " emptyWindows="+emptyWindows+" peakSilenceUs="+peakSilence+" outputGapCounts33_50_100="+totalGap33+"/"+totalGap50+"/"+totalGap100+
            " ptsGapCounts33_50_100="+totalPts33+"/"+totalPts50+"/"+totalPts100+" payloadMbps="+(totalMs>0?totalBytes*0.008/totalMs:0)+
            " cadenceTargetFps="+targetFps+" ptsCadenceBins="+bins(totalPtsCadence)+" outCadenceBins="+bins(totalOutCadence)+
            " ptsMeanAbsDeviationUs="+mean(totalPtsDeviation,totalPtsCadence)+" outMeanAbsDeviationUs="+mean(totalOutDeviation,totalOutCadence)+" fpsOutsideTarget1Windows="+totalOutsideTarget+
            " stageAgeP50UpperMs="+stageAgeUpperMs(50)+" stageAgeP95UpperMs="+stageAgeUpperMs(95)+" stageAgeP99UpperMs="+stageAgeUpperMs(99)+" stageAgeSamples="+ageCount+" ageOver1000ms="+ageHistogram[1001];
    }
}
