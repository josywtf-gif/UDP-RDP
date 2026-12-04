package com.udprdp.codecprobe;
public final class SourceProbeProfileTest {
    public static void main(String[] args){
        long origin=123456;
        if(SourceProbeProfile.AUTO_COUNT!=64||SourceProbeProfile.AUTO_SECONDS!=5760)throw new AssertionError("duration");
        for(int i=0;i<64;i++){
            int hz=i<32?60:120,k=i%32;SourceProbeProfile p=SourceProbeProfile.autoStage(i);
            if(p==null||SourceProbeProfile.displayHz(i)!=hz||SourceProbeProfile.slotEnd(origin,i)!=origin+(i+1)*90000L
                ||SourceProbeProfile.warmupEnd(origin,i)!=origin+i*90000L+10000L)throw new AssertionError("slot "+i);
            if((k==0||k==31)&&p!=SourceProbeProfile.BASELINE)throw new AssertionError("baseline");
            if(p.fps()!=0&&(p.maxFps(hz)<p.fps()||p.bitrate()<=0))throw new AssertionError("profile "+p);
        }
        if(SourceProbeProfile.REFERENCE.maxFps(60)!=70||SourceProbeProfile.REFERENCE.maxFps(120)!=60||
            SourceProbeProfile.HEVC_ALT.maxFps(60)!=60||SourceProbeProfile.HEVC_ALT.maxFps(120)!=70||
            SourceProbeProfile.NATIVE30.width()!=2510||SourceProbeProfile.NATIVE30.height()!=1156||
            SourceProbeProfile.NATIVE30.bitrate()!=16000000||SourceProbeProfile.NATIVE31.maxFps(120)!=31||
            SourceProbeProfile.RATE120.requestedRate()!=120||SourceProbeProfile.NO_RATE.requestedRate()!=0||
            SourceProbeProfile.IDR5.idrSeconds()!=5||SourceProbeProfile.IDR30.idrSeconds()!=30||
            !SourceProbeProfile.NATIVE_HEVC30.mime().equals("video/hevc")||
            !SourceProbeProfile.matchesHz(59.94f,60)||SourceProbeProfile.matchesHz(120,90))throw new AssertionError("policy");
        System.out.println("SourceProbeProfileTest PASS");
    }
}
