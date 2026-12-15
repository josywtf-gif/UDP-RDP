package com.udprdp.common

import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.NetworkInterface

/** Immutable per-interface route, used by LAN. Never bind the whole Android process.
 * Older kernels may reject SO_BINDTODEVICE. In that case only a unique
 * subnet with a verified kernel route is allowed; overlapping routes fail
 * closed instead of silently sending through the router. */
class LocalRoute(val local: Inet4Address, val interfaceName: String) {
    companion object {
        internal fun overlappingSubnets(a:ByteArray,aBits:Int,b:ByteArray,bBits:Int):Boolean =
            aBits in 1..32 && bBits in 1..32 && sameSubnet(a,b,minOf(aBits,bBits))
        internal fun sameSubnet(a:ByteArray,b:ByteArray,bits:Int):Boolean {
            if(a.size!=4 || b.size!=4 || bits !in 1..32)return false
            for(i in 0 until bits)
                if(((a[i/8].toInt() xor b[i/8].toInt()) and (128 shr (i%8)))!=0)return false
            return true
        }
    }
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
                !sameSubnet(local.address, peer.address, bits))) return false
        if (pinned) return true
        // Both directions of prefix containment are covered by min(prefix).
        val overlap = NetworkInterface.getNetworkInterfaces().toList().any { other ->
            other.name != interfaceName && other.isUp && !other.isLoopback &&
                other.interfaceAddresses.any { candidate ->
                    val ip = candidate.address as? Inet4Address
                    val prefix = candidate.networkPrefixLength.toInt()
                    ip != null && prefix in 1..32 &&
                        overlappingSubnets(local.address,bits,ip.address,prefix)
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


// ConnectivityManager exposes client networks; tethering downstream interfaces
// may not be represented as Networks. Only consider LAN-like NICs.
object LanRoute {
    /** A new session must have its own peer-route proof, even when it
     * arrives from the same endpoint as the currently established session. */
    fun requiresPeerValidation(established:Boolean,startsDifferentSession:Boolean):Boolean =
        !established || startsDifferentSession

    internal fun isLanInterface(name:String):Boolean =
        Regex("(?i)(wlan|swlan|wifi|ap|softap|sap|eth|en)[a-z0-9_.-]*").matches(name) &&
            !name.contains("p2p",true)

    private fun routes(context:Context,previous:LocalRoute?):List<LocalRoute> {
        val addresses=linkedSetOf<Pair<Inet4Address,String>>()
        val excluded=mutableSetOf<String>()
        runCatching {
            val cm=context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching
            val active=cm.activeNetwork
            for(network in cm.allNetworks.sortedByDescending { it==active }) {
                val caps=cm.getNetworkCapabilities(network) ?: continue
                val lp=cm.getLinkProperties(network) ?: continue
                val iface=lp.interfaceName ?: continue
                if(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                    (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) {
                    excluded.add(iface);continue
                }
                if(iface.contains("p2p",true))continue
                for(link in lp.linkAddresses) {
                    val ip=link.address as? Inet4Address ?: continue
                    if(!ip.isLoopbackAddress && !ip.isLinkLocalAddress)addresses.add(ip to iface)
                }
            }
        }
        runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter {
                it.isUp && !it.isLoopback && it.name !in excluded && isLanInterface(it.name)
            }.forEach { nic ->
                nic.interfaceAddresses.forEach { link ->
                    val ip=link.address as? Inet4Address
                    if(ip!=null && ip.isSiteLocalAddress && !ip.isLinkLocalAddress)addresses.add(ip to nic.name)
                }
            }
        }
        return addresses.map { (ip,iface) ->
            previous?.takeIf { it.local==ip && it.interfaceName==iface } ?: LocalRoute(ip,iface)
        }
    }

    fun candidates(context:Context,previous:LocalRoute?=null):List<LocalRoute> =
        routes(context,previous).filter { it.valid() }

    fun find(context:Context, peer:InetAddress?=null, previous:LocalRoute?=null):LocalRoute? =
        routes(context,previous).firstOrNull { it.valid(peer) }
}
