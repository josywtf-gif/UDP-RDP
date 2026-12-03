package com.udprdp.codecprobe;

public final class SourceProbeProfileTest {
    public static void main(String[] args){
        String[] ids={"baseline","sync","rate60","noFpsCap","noVendor","720p","captureOnly","cap63","cap65","cap70"};
        int[] caps={61,61,61,0,61,61,0,63,65,70};
        String[] labels=SourceProbeProfile.labels();
        if(labels.length!=ids.length)throw new AssertionError("menu size");
        for(int i=0;i<ids.length;i++){
            SourceProbeProfile p=SourceProbeProfile.fromIndex(i);
            if(p==null||!ids[i].equals(p.id)||p.maxFps!=caps[i]||!labels[i].equals(p.label)||p.label.isEmpty())
                throw new AssertionError("profile "+i);
        }
        if(SourceProbeProfile.fromIndex(-1)!=null||SourceProbeProfile.fromIndex(ids.length)!=null)
            throw new AssertionError("invalid index");
        System.out.println("SourceProbeProfileTest PASS");
    }
}
