package com.udprdp.codecprobe;
import java.net.*;
public final class LoopbackAddressTest {
    public static void main(String[] args) throws Exception {
        InetAddress local=InetAddress.getByName(LoopbackAddress.HOST);
        if(!LoopbackAddress.matches(local)||LoopbackAddress.matches(null)||LoopbackAddress.matches(InetAddress.getByName("127.0.0.2"))||LoopbackAddress.matches(InetAddress.getByName("192.0.2.1")))throw new AssertionError("loopback address policy");
        try(DatagramSocket rx=new DatagramSocket(0,local);DatagramSocket tx=new DatagramSocket(0,local)){
            rx.setSoTimeout(2000);byte[] bytes={1,2,3};tx.send(new DatagramPacket(bytes,bytes.length,local,rx.getLocalPort()));
            DatagramPacket p=new DatagramPacket(new byte[8],8);rx.receive(p);
            if(!LoopbackAddress.matches(p.getAddress())||p.getLength()!=3||p.getData()[2]!=3)throw new AssertionError("local UDP roundtrip");
        }
        System.out.println("LoopbackAddressTest PASS");
    }
}
