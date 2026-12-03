package com.udprdp.codecprobe;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Diagnostic only: recognize Annex B / four-byte lengths; unknown framing is not negative evidence. */
final class LayerEvidence {
    final int[] layers = new int[8];
    int unknown, vcl, idr, nonIdr;
    private static int prefix(ByteBuffer b, int i, int end) {
        if (i+3<=end && b.get(i)==0 && b.get(i+1)==0 && b.get(i+2)==1) return 3;
        if (i+4<=end && b.get(i)==0 && b.get(i+1)==0 && b.get(i+2)==0 && b.get(i+3)==1) return 4;
        return 0;
    }
    void inspect(ByteBuffer data, boolean hevc) {
        ByteBuffer b=data.duplicate().order(java.nio.ByteOrder.BIG_ENDIAN);
        int start=b.position(), end=b.limit();
        if (prefix(b,start,end)>0) {
            for (int i=start; i<end;) {
                int p=prefix(b,i,end);
                if (p==0) { unknown++; return; }
                int first=i+p, next=first;
                while (next<end && prefix(b,next,end)==0) next++;
                nal(b,first,next-first,hevc);
                i=next;
            }
        } else {
            // Validate the entire framing before counting any NAL.
            for (int i=start; i<end;) {
                if (end-i<4) { unknown++; return; }
                int n=b.getInt(i);
                if (n<=0 || n>end-i-4) { unknown++; return; }
                i+=4+n;
            }
            for (int i=start;i<end;) {
                int n=b.getInt(i); nal(b,i+4,n,hevc); i+=4+n;
            }
        }
    }
    private void nal(ByteBuffer b,int i,int n,boolean hevc) {
        if (n<1 || (hevc && n<2)) { unknown++; return; }
        int h=b.get(i)&255;
        if (hevc) {
            int type=(h>>1)&63;
            if (type<=31) {
                int id=(b.get(i+1)&7)-1;
                if (id<0) { unknown++; return; }
                layers[id]++; vcl++;
                if (type==19 || type==20) idr++; else nonIdr++;
            }
        } else {
            int type=h&31;
            if (type>=1 && type<=5) { vcl++; if(type==5)idr++;else nonIdr++; }
            // SVC prefix or coded slice extension only. Ordinary AVC slices do
            // not expose a temporal ID here; never assume they are layer zero.
            if ((type==14 || type==20) && n>=4 && (b.get(i+1)&128)!=0)
                layers[(b.get(i+3)&224)>>5]++;
        }
    }
    boolean twoLayers() { return layers[0]>0 && layers[1]>0; }
    @Override public String toString() {
        return "nalLayers="+Arrays.toString(layers)+" vcl="+vcl+" idr="+idr+" nonIdr="+nonIdr+" unknown="+unknown;
    }
}
