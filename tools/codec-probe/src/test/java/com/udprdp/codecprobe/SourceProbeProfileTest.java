package com.udprdp.codecprobe;
public final class SourceProbeProfileTest {
    public static void main(String[] args){
        String[] ids={"baseline","cap60","cap61","cap65","fps30cap30","fps30cap31","fps30cap35","captureOnly","hevcCap60","baseline"};
        int[] caps={70,60,61,65,30,31,35,0,60,70};
        int[] fps={60,60,60,60,30,30,30,0,60,60};
        long origin=123456;
        if(SourceProbeProfile.AUTO_COUNT!=30||SourceProbeProfile.AUTO_SECONDS!=1800)throw new AssertionError("duration");
        for(int i=0;i<30;i++){
            int k=i%10;SourceProbeProfile p=SourceProbeProfile.autoStage(i);
            if(!ids[k].equals(p.id)||p.maxFps!=caps[k]||p.fps()!=fps[k]||SourceProbeProfile.displayHz(i)!=60+30*(i/10)
                ||SourceProbeProfile.slotEnd(origin,i)!=origin+(i+1)*60000L
                ||SourceProbeProfile.warmupEnd(origin,i)!=origin+i*60000L+10000L)throw new AssertionError("slot "+i);
            if(p.width()!=2344||p.height()!=1080||p.idrSeconds()!=10||p.requestedRate()!=(p.fps()==30?45:90))throw new AssertionError("profile "+p);
            if(!p.mime().equals(k==8?"video/hevc":"video/avc"))throw new AssertionError("mime");
        }
        if(!SourceProbeProfile.matchesHz(59.94f,60)||SourceProbeProfile.matchesHz(120,90)||SourceProbeProfile.matchesHz(-1,60))throw new AssertionError("Hz");
        System.out.println("SourceProbeProfileTest PASS");
    }
}
