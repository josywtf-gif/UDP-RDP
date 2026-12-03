package com.udprdp.codecprobe;

public final class SourceProbeProfileTest {
    public static void main(String[] args){
        String[] ids={"baseline","sync","rate60","noFpsCap","noVendor","720p","captureOnly","cap63","cap65","cap70","noRate","noLowLatency"};
        int[] caps={61,61,61,0,61,61,0,63,65,70,61,61};
        String[] labels=SourceProbeProfile.labels();
        if(labels.length!=ids.length)throw new AssertionError("menu size");
        for(int i=0;i<ids.length;i++){
            SourceProbeProfile p=SourceProbeProfile.fromIndex(i);
            if(p==null||!ids[i].equals(p.id)||p.maxFps!=caps[i]||!labels[i].equals(p.label)||p.label.isEmpty())
                throw new AssertionError("profile "+i);
        }
        if(SourceProbeProfile.fromIndex(-1)!=null||SourceProbeProfile.fromIndex(ids.length)!=null)
            throw new AssertionError("invalid index");
        String[] auto={"baseline","cap63","cap65","cap70","noFpsCap","noRate","noLowLatency","baseline"};
        long origin=123456;
        if(SourceProbeProfile.AUTO_COUNT!=auto.length||SourceProbeProfile.AUTO_SECONDS!=720)throw new AssertionError("duration");
        for(int i=0;i<auto.length;i++){
            if(!auto[i].equals(SourceProbeProfile.autoStage(i).id)
                ||SourceProbeProfile.slotEnd(origin,i)!=origin+(i+1)*90000L
                ||SourceProbeProfile.warmupEnd(origin,i)!=origin+i*90000L+10000L)
                throw new AssertionError("auto stage "+i);
        }
        System.out.println("SourceProbeProfileTest PASS");
    }
}
