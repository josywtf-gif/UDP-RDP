package com.udprdp.common

import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface

/** Immutable per-group route. Never bind the whole Android process to P2P.
 * Older kernels may reject SO_BINDTODEVICE. In that case only a unique
 * subnet with a verified kernel route is allowed; overlapping routes fail
 * closed instead of silently sending through the router. */
class P2pRoute(val local: Inet4Address, val interfaceName: String) {
    val pinned: Boolean by lazy {
        runCatching { DatagramSocket().use { NativeVideo.pinInterface(it, interfaceName) } }.getOrDefault(false)
    }

    fun valid(peer: InetAddress? = null): Boolean {
        return runCatching {
        val nic = NetworkInterface.getByName(interfaceName) ?: return false
        if (!nic.isUp) return false
        val subnet = nic.interfaceAddresses.firstOrNull { it.address == local } ?: return false
        val bits = subnet.networkPrefixLength.toInt()
        if (bits !in 1..32) return false
        if (peer != null && (peer !is Inet4Address || peer == local ||
                !WifiDirectLink.sameSubnet(local.address, peer.address, bits))) return false
        if (pinned) return true
        // Both directions of prefix containment are covered by min(prefix).
        val overlap = NetworkInterface.getNetworkInterfaces().toList().any { other ->
            other.name != interfaceName && other.isUp && !other.isLoopback &&
                other.interfaceAddresses.any { candidate ->
                    val ip = candidate.address as? Inet4Address
                    val prefix = candidate.networkPrefixLength.toInt()
                    ip != null && prefix in 1..32 &&
                        WifiDirectLink.overlappingSubnets(local.address,bits,ip.address,prefix)
                }
        }
        if (overlap) return false
        peer == null || DatagramSocket().use { probe ->
            probe.connect(peer, Wire.CONTROL)
            probe.localAddress == local
        }
        }.getOrDefault(false)
    }

    /** Apply before bind/connect. No unrestricted socket if pinning failed. */
    fun prepare(socket: DatagramSocket, peer: InetAddress? = null) {
        check(valid(peer)) { "Wi-Fi Direct: конфликт маршрутов или потеря P2P" }
        if (pinned) check(NativeVideo.pinInterface(socket, interfaceName)) {
            "Wi-Fi Direct: не удалось закрепить сокет за P2P"
        }
    }
}
