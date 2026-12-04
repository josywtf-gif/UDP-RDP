package com.udprdp.codecprobe;
import java.net.InetAddress;
public final class LoopbackAddress {
    private LoopbackAddress(){}
    public static final String HOST="127.0.0.1";
    public static boolean matches(InetAddress address){
        return address!=null && HOST.equals(address.getHostAddress());
    }
}
