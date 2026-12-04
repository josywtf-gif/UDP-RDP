package com.udprdp.codecprobe;

public final class SourceProbeProfileTest {
    public static void main(String[] args){
        String[] ids={"baseline","sync","rate60","noFpsCap","noVendor","720p","captureOnly","cap63","cap65","cap70","noRate","noLowLatency","rate120","hevc","1080p16x9"};
        int[] caps={70,70,70,0,70,70,0,63,65,70,70,70,70,70,70};
        String[] labels=SourceProbeProfile.labels();
        if(labels.length!=ids.length)throw new AssertionError("menu size");
        for(int i=0;i<ids.length;i++){
            SourceProbeProfile p=SourceProbeProfile.fromIndex(i);
            if(p==null||!ids[i].equals(p.id)||p.maxFps!=caps[i]||!labels[i].equals(p.label)||p.label.isEmpty())
                throw new AssertionError("profile "+i);
        }
        if(SourceProbeProfile.fromIndex(-1)!=null||SourceProbeProfile.fromIndex(ids.length)!=null)
            throw new AssertionError("invalid index");
        String[] auto={"baseline","sync","rate60","rate120","noVendor","noRate","noLowLatency","hevc","1080p16x9","720p","captureOnly","baseline"};
        long origin=123456;
        if(SourceProbeProfile.AUTO_COUNT!=auto.length||SourceProbeProfile.AUTO_SECONDS!=1080)throw new AssertionError("duration");
        for(int i=0;i<auto.length;i++){
            if(!auto[i].equals(SourceProbeProfile.autoStage(i).id)
                ||SourceProbeProfile.slotEnd(origin,i)!=origin+(i+1)*90000L
                ||SourceProbeProfile.warmupEnd(origin,i)!=origin+i*90000L+10000L)
                throw new AssertionError("auto stage "+i);
        }
        for(int i=0;i<auto.length;i++){
            SourceProbeProfile p=SourceProbeProfile.autoStage(i);
            if(p!=SourceProbeProfile.CAPTURE_ONLY&&p.maxFps!=70)throw new AssertionError("current cap "+p);
            if(p.width()!=(p==SourceProbeProfile.P720?1560:p==SourceProbeProfile.P1080_16_9?1920:2344)
                ||p.height()!=(p==SourceProbeProfile.P720?720:1080))throw new AssertionError("geometry "+p);
            if(!p.mime().equals(p==SourceProbeProfile.HEVC?"video/hevc":"video/avc"))throw new AssertionError("mime "+p);
            if(p.requestedRate()!=(p==SourceProbeProfile.RATE60?60:p==SourceProbeProfile.RATE120?120:p==SourceProbeProfile.NO_RATE?0:90))
                throw new AssertionError("rate "+p);
        }
        System.out.println("SourceProbeProfileTest PASS");
    }
}
