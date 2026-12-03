package com.udprdp.codecprobe;
import java.nio.ByteBuffer;
public final class LayerEvidenceTest {
    public static void main(String[] args) {
        LayerEvidence h=new LayerEvidence();
        h.inspect(ByteBuffer.wrap(new byte[]{0,0,1,38,1,42,0,0,0,1,2,2,42}),true);
        if(!h.twoLayers() || h.idr!=1 || h.nonIdr!=1)throw new AssertionError(h);
        LayerEvidence a=new LayerEvidence();
        a.inspect(ByteBuffer.wrap(new byte[]{0,0,0,4,14,(byte)128,0,0,0,0,0,4,14,(byte)128,0,32}),false);
        if(!a.twoLayers())throw new AssertionError(a);
        LayerEvidence opaque=new LayerEvidence();
        opaque.inspect(ByteBuffer.wrap(new byte[]{0,0,0,8,2,2}),true);
        if(opaque.twoLayers() || opaque.unknown!=1)throw new AssertionError(opaque);
        LayerEvidence ordinary=new LayerEvidence();
        ordinary.inspect(ByteBuffer.wrap(new byte[]{0,0,1,5,42}),false);
        if(ordinary.twoLayers() || ordinary.layers[0]!=0 || ordinary.idr!=1)throw new AssertionError(ordinary);
        System.out.println("Codec probe NAL evidence tests passed");
    }
}
