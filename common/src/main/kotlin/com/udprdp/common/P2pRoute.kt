package com.udprdp.common

import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.NetworkInterface

/** Immutable per-interface route, shared by LAN and P2P. Never bind the whole Android process.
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
        check(valid(peer)) { "Сетевой интерфейс недоступен или конфликт маршрутов" }
        if (pinned) check(NativeVideo.pinInterface(socket, interfaceName)) {
            "Не удалось закрепить сокет за сетевым интерфейсом"
        }
    }
}


// Only Android-reported LAN networks; exclude cellular, VPN and P2P.
object LanRoute {
    fun find(context:Context, peer:InetAddress?=null, previous:P2pRoute?=null):P2pRoute? {
        return runCatching {
            val cm=context.getSystemService(ConnectivityManager::class.java) ?: return null
            val active=cm.activeNetwork
            for(network in cm.allNetworks.sortedByDescending { it==active }) {
                val caps=cm.getNetworkCapabilities(network) ?: continue
                if(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                    (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)))continue
                val lp=cm.getLinkProperties(network) ?: continue
                val iface=lp.interfaceName ?: continue
                if(iface.startsWith("p2p",true))continue
                for(link in lp.linkAddresses) {
                    val ip=link.address as? Inet4Address ?: continue
                    if(ip.isLoopbackAddress || ip.isLinkLocalAddress)continue
                    if(peer!=null && (peer !is Inet4Address || !WifiDirectLink.sameSubnet(ip.address,peer.address,link.prefixLength)))continue
                    val route=previous?.takeIf { it.local==ip && it.interfaceName==iface } ?: P2pRoute(ip,iface)
                    if(route.valid(peer))return route
                }
            }
            null
        }.getOrNull()
    }
}
