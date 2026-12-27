package com.udprdp.codecprobe;
public final class SourceProbeProfileTest {
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        check(SourceProbeProfile.AUTO_COUNT==45&&SourceProbeProfile.AUTO_SECONDS==2820);
        check(SourceProbeProfile.DISPLAY_HZ==60&&SourceProbeProfile.matchesHz(59.94f)&&!SourceProbeProfile.matchesHz(90)&&!SourceProbeProfile.matchesHz(120)&&!SourceProbeProfile.matchesHz(Float.NaN));
        check(SourceProbeProfile.autoStage(0)==SourceProbeProfile.CAPTURE_ONLY);
        int variants=0,controls=0;
        for(int i=1;i<40;i++){
            SourceProbeProfile p=SourceProbeProfile.autoStage(i);
            check(p!=null&&SourceProbeProfile.durationSeconds(i)==60);
            if(p==SourceProbeProfile.REFERENCE){check(variants<=3);variants=0;controls++;}
            else variants++;
            if(p.fps()!=0)check(p.maxFps()>=p.fps()&&p.bitrate()>0);
        }
        check(controls==11&&variants==0);
        check(SourceProbeProfile.autoStage(40)==SourceProbeProfile.CHECK_REF);
        check(SourceProbeProfile.autoStage(41)==SourceProbeProfile.CHECK_COMBO);
        check(SourceProbeProfile.autoStage(42)==SourceProbeProfile.CHECK_COMBO);
        check(SourceProbeProfile.autoStage(43)==SourceProbeProfile.CHECK_REF);
        check(SourceProbeProfile.autoStage(44)==SourceProbeProfile.FINAL);
        check(SourceProbeProfile.durationSeconds(44)==180&&SourceProbeProfile.remainingMs(0)==2820000&&SourceProbeProfile.remainingMs(44)==180000&&SourceProbeProfile.remainingMs(45)==0);
        check(SourceProbeProfile.REFERENCE.maxFps()==70&&SourceProbeProfile.HEVC_ALT.maxFps()==60);
        check(SourceProbeProfile.RATE120.requestedRate()==120&&SourceProbeProfile.NO_RATE.requestedRate()==0);
        check(SourceProbeProfile.NATIVE30.width()==2510&&SourceProbeProfile.NATIVE30.height()==1156&&SourceProbeProfile.NATIVE31.maxFps()==31);
        check(SourceProbeProfile.CHECK_COMBO.combo()&&SourceProbeProfile.FINAL.combo()&&!SourceProbeProfile.CHECK_REF.combo());
        check(SourceProbeProfile.GAME_COUNT==4&&SourceProbeProfile.GAME_SLOT_SECONDS==40);
        check(SourceProbeProfile.gameWarmupSeconds(0)==20&&SourceProbeProfile.gameWarmupSeconds(1)==10);
        check(SourceProbeProfile.gameStage(0).captureOnly()&&SourceProbeProfile.gameStage(3).captureOnly());
        for(int i=1;i<=2;i++){SourceProbeProfile p=SourceProbeProfile.gameStage(i);check(p.width()==1920&&p.height()==1080&&p.fps()==60&&p.requestedRate()==90&&p.bitrate()==10000000&&p.idrSeconds()==-1);}
        check(SourceProbeProfile.gameStage(1).maxFps()==70&&SourceProbeProfile.gameStage(2).maxFps()==0);
        System.out.println("SourceProbeProfileTest PASS");
    }
}
