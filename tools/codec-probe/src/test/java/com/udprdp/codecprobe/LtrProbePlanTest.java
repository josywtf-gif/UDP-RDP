package com.udprdp.codecprobe;
public final class LtrProbePlanTest {
    public static void main(String[] args) {
        int omitted=0,commands=0;
        for(int i=0;i<180;i++){if(LtrProbePlan.omit(i))omitted++;if(LtrProbePlan.command(i)!=null)commands++;}
        check(omitted==30&&commands==2);
        check(!LtrProbePlan.omit(59)&&LtrProbePlan.omit(60)&&LtrProbePlan.omit(89)&&!LtrProbePlan.omit(90));
        check(LtrProbePlan.command(30)==LtrProbePlan.Command.MARK&&!LtrProbePlan.omit(30));
        check(LtrProbePlan.command(90)==LtrProbePlan.Command.USE&&!LtrProbePlan.omit(90));
        check(LtrProbePlan.ptsUs(30)==500000&&LtrProbePlan.ptsUs(90)==1500000);
        System.out.println("LTR probe schedule PASS");
    }
    private static void check(boolean ok){if(!ok)throw new AssertionError();}
}
