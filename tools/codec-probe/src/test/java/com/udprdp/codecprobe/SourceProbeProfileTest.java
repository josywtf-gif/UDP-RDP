package com.udprdp.codecprobe;
public final class SourceProbeProfileTest {
    public static void main(String[] args){
        String[] ids={"baseline","sync","rate60","rate120","noVendor","noRate","noLowLatency","noLatency","cap61","cap65","cap75","baseline","hevc","1080p16x9","720p","idr30","vbr","fps30","captureOnly","baseline"};
        int[] caps={70,70,70,70,70,70,70,70,61,65,75,70,70,70,70,70,70,35,0,70};
        long origin=123456;
        if(SourceProbeProfile.AUTO_COUNT!=20||SourceProbeProfile.AUTO_SECONDS!=1800||ids.length!=caps.length)throw new AssertionError("duration");
        for(int i=0;i<ids.length;i++){
            SourceProbeProfile p=SourceProbeProfile.autoStage(i);
            if(!ids[i].equals(p.id)||p.maxFps!=caps[i]||SourceProbeProfile.slotEnd(origin,i)!=origin+(i+1)*90000L
                ||SourceProbeProfile.warmupEnd(origin,i)!=origin+i*90000L+10000L)throw new AssertionError("slot "+i);
            if(p.width()!=(p==SourceProbeProfile.P720?1560:p==SourceProbeProfile.P1080_16_9?1920:2344)
                ||p.height()!=(p==SourceProbeProfile.P720?720:1080))throw new AssertionError("geometry "+p);
            if(!p.mime().equals(p==SourceProbeProfile.HEVC?"video/hevc":"video/avc"))throw new AssertionError("mime "+p);
            if(p.fps()!=(p==SourceProbeProfile.FPS30?30:60)||p.idrSeconds()!=(p==SourceProbeProfile.IDR30?30:10))throw new AssertionError("fps/idR "+p);
            if(p.requestedRate()!=(p==SourceProbeProfile.RATE60?60:p==SourceProbeProfile.RATE120?120:p==SourceProbeProfile.NO_RATE?0:p==SourceProbeProfile.FPS30?45:90))throw new AssertionError("rate "+p);
        }
        System.out.println("SourceProbeProfileTest PASS");
    }
}
