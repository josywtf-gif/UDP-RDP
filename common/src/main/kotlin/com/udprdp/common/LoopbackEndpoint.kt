package com.udprdp.common

import java.net.InetAddress
import java.util.concurrent.atomic.AtomicReference

/** Explicit opt-in local video endpoint; never reuse USB's listener or LAN discovery. */
object LoopbackEndpoint {
    const val HOST="127.0.0.1"
    const val VIDEO=50007
    fun matches(host:InetAddress)=host.address.contentEquals(byteArrayOf(127,0,0,1))
    fun requireLocal(host:InetAddress,hasRoute:Boolean,nativeUdp:Boolean) {
        require(matches(host) && !hasRoute && nativeUdp) { "Loopback requires local IPv4 RTP" }
    }
    /** One complete P access unit after FEC; never drop a key or an already broken chain. */
    class OneShotLoss {
        private val pending=AtomicReference<((Int)->Unit)?>(null)
        fun arm(onDrop:(Int)->Unit)=pending.compareAndSet(null,onDrop)
        fun take(key:Boolean,waitingKey:Boolean):((Int)->Unit)? =
            if(key || waitingKey)null else pending.getAndSet(null)
    }
}
