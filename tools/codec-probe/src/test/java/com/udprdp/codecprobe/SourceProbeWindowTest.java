package com.udprdp.codecprobe;
public final class SourceProbeWindowTest {
    private static void has(String s,String v){if(!s.contains(v))throw new AssertionError(s+" missing "+v);}
    public static void main(String[] args){
        SourceProbeWindow w=new SourceProbeWindow();
        w.observe(1000000,990000,10,false);w.observe(1160000,1000000,20,true);w.observe(1170000,1180000,30,false);
        String s=w.snapshot(1200000,1000);has(s,"frames=3 ");has(s,"validAge=2 ");has(s,"invalidAge=1 ");has(s,"p50Us=10000 ");
        has(s,"p95Us=160000 ");has(s,"old150ms=1 ");has(s,"outputGapUs=160000 ");has(s,"bytes=60 ");has(s,"maxKeyBytes=20 ");
        if(w.lastFps!=3.0||w.lastP95Us!=160000||w.lastP99Us!=160000||w.lastGapUs!=160000||Math.abs(w.lastMbps-0.00048)>1e-10)throw new AssertionError("HUD metrics");
        s=w.snapshot(2200000,1000);has(s,"frames=0 ");has(s,"p95Us=-1 ");has(s,"silenceUs=1030000 ");
        if(w.lastFps!=0||w.lastP95Us!=-1||w.lastP99Us!=-1||w.lastMbps!=0)throw new AssertionError("empty HUD window");
        w.observe(2300000,1190000,1,false);has(w.snapshot(2300000,100),"outputGapUs=1130000 ");
        w.observe(2400000,1180000,1,false);has(w.snapshot(2400000,100),"backwards=1 ");
        for(int i=0;i<1100;i++)w.observe(3000000+i,2999000+i,1,false);
        w.partial();s=w.snapshot(3100000,100);has(s,"frames=1100 ");has(s,"sampledAge=1024 ");has(s,"partialBuffers=1");
        has(w.summary(),"frames=1105 ");has(w.summary(),"old150ms=3 ");has(w.summary(),"partialBuffers=1 ");
        SourceProbeWindow fresh=new SourceProbeWindow();
        fresh.observe(5000000,4990000,100,false);fresh.snapshot(5000000,1000);
        has(fresh.summary(),"frames=1 ");has(fresh.summary(),"outputGapUs=0 ");
        SourceProbeWindow gaps=new SourceProbeWindow();
        gaps.observe(1000000,990000,1000,false);
        gaps.observe(1040000,1030000,1000,false);
        gaps.observe(1160000,1150000,1000,false);
        s=gaps.snapshot(1200000,1000);has(s,"outputGapCounts33_50_100=2/1/1 ");has(s,"ptsGapCounts33_50_100=2/1/1 ");has(s,"payloadMbps=0.024 ");
        gaps.snapshot(2200000,1000);
        has(gaps.summary(),"emptyWindows=1 ");has(gaps.summary(),"peakSilenceUs=1040000 ");has(gaps.summary(),"outputGapCounts33_50_100=2/1/1 ");
        SourceProbeWindow thirty=new SourceProbeWindow(30);
        thirty.observe(1000000,990000,10,false);thirty.observe(1033333,1023333,10,false);thirty.observe(1040000,1030000,10,false);thirty.observe(1100000,1090000,10,false);
        s=thirty.snapshot(1100000,1000);has(s,"ptsCadenceBins=1/1/0/1 ");has(s,"outCadenceBins=1/1/0/1 ");has(s,"fpsOutsideTarget1=1");
        thirty.snapshot(2100000,1000);has(thirty.summary(),"ptsCadenceBins=1/1/0/1 ");has(thirty.summary(),"fpsOutsideTarget1Windows=2");
        SourceProbeWindow capture=new SourceProbeWindow(0);capture.observe(1000000,990000,0,false);capture.observe(1010000,1000000,0,false);has(capture.snapshot(1010000,1000),"ptsCadenceBins=0/0/0/0 ");
        SourceProbeWindow hist=new SourceProbeWindow();
        hist.observe(2000000,1999501,1,false);hist.observe(2100000,2089999,1,false);hist.snapshot(2100000,1000);
        hist.observe(4000000,2000000,1,false);hist.snapshot(4000000,1900);
        has(hist.summary(),"stageAgeP50UpperMs=11 ");has(hist.summary(),"stageAgeP95UpperMs=1001 ");has(hist.summary(),"stageAgeSamples=3 ");has(hist.summary(),"ageOver1000ms=1");
        SourceProbeWindow candidate=new SourceProbeWindow(60);
        long now=1000000;
        for(int sec=0;sec<50;sec++){
            for(int frame=0;frame<60;frame++){now+=16667;candidate.observe(now,now-12000,1,frame==0);}
            candidate.snapshot(now,1000);
        }
        if(candidate.candidateScore()==Long.MAX_VALUE)throw new AssertionError("eligible candidate");
        has(candidate.summary(),"stageKeyFrames=50 ");has(candidate.summary(),"stageMaxKeyAgeUs=12000 ");
        candidate.observe(now+16667,now+16667-160000,1,false);candidate.snapshot(now+16667,1000);
        if(candidate.candidateScore()!=Long.MAX_VALUE)throw new AssertionError("reject old frame");
        SourceProbeWindow stale=new SourceProbeWindow();
        stale.observe(1000000,800000,1,false);stale.observe(1016667,816667,1,false);stale.observe(1033334,1023334,1,false);
        stale.snapshot(1033334,1000);has(stale.summary(),"oldRuns=1 ");has(stale.summary(),"longestOldRunUs=33334");
        has(candidate.summary(),"stageOutputGapP95UpperMs=17 ");has(candidate.summary(),"output1pctLowFpsLowerBound=58.8235294117647");
        SourceProbeWindow sizes=new SourceProbeWindow();
        sizes.observe(1000000,990000,128*1024,false);sizes.observe(1016667,1006667,256*1024+1,false);sizes.observe(1033334,1023334,512*1024+1,false);sizes.observe(1050001,1040001,900*1024,true);sizes.snapshot(1050001,1000);
        has(sizes.summary(),"nonKeyFrames=3 ");has(sizes.summary(),"maxNonKeyBytes=524289 ");has(sizes.summary(),"nonKeyP95UpperKiB=513 ");has(sizes.summary(),"nonKeyOver128_256_512KiB=2/2/1");
        SourceProbeWindow peaks=new SourceProbeWindow();peaks.observe(1000000,990000,500000,false);peaks.observe(1016667,1006667,900000,true);
        has(peaks.snapshot(1016667,1000),"windowMaxNonKeyBytes=500000");
        has(peaks.snapshot(2016667,1000),"windowMaxNonKeyBytes=0");has(peaks.summary(),"maxNonKeyBytes=500000 ");
        SourceProbeWindow qp=new SourceProbeWindow();
        qp.observeEncodingStats(30,2,1000,false);
        qp.observeEncodingStats(40,2,200000,false);
        qp.observeEncodingStats(51,1,1000000,true);
        qp.observeEncodingStats(-1,1,300000,false);
        has(qp.summary(),"nonKeyQpSamples=2 nonKeyQpMean=35.0 nonKeyQpMin=30 nonKeyQpMax=40");
        has(qp.summary(),"largeQpSamples=1 largeQpMean=40.0 qpAtLargestNonKey=-1 reportedNonKeyP=2 reportedNonKeyI=1");
        SourceProbeWindow missing=new SourceProbeWindow();
        has(missing.summary(),"nonKeyQpSamples=0 nonKeyQpMean=-1.0");
        System.out.println("Source probe window tests passed");
    }
}
