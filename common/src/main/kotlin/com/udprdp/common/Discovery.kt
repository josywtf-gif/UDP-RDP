package com.udprdp.common

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.net.*
import java.util.concurrent.atomic.AtomicBoolean
import android.util.Log
import org.json.JSONObject
import kotlin.concurrent.thread

data class Tv(val name: String, val model: String, val ip: String, val directId:String="")
class Discovery(private val context: Context, private val receiver: Boolean, private val found: (Tv)->Unit = {}) {
    private val active = AtomicBoolean(false)
    // Existing sessions use unicast; no app discovery broadcasts or replies during playback.
    @Volatile var quietWhen: () -> Boolean = { false }
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val multicast = context.applicationContext.getSystemService(WifiManager::class.java)?.createMulticastLock("udprdp")
    @Volatile private var socket: DatagramSocket? = null
    private val candidates=java.util.concurrent.ConcurrentHashMap<String,InetAddress>()
    private val epoch=java.util.concurrent.atomic.AtomicInteger()
    private var registered = false
    private var browsing = false
    private val registration = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) { registered = true; if (!active.get()) runCatching { nsd.unregisterService(this) } }
        override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) { Log.w("UDP-RDP","LAN NSD register failed: $error") }
        override fun onServiceUnregistered(info: NsdServiceInfo) { registered = false }
        override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {}
    }
    private val listener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) { browsing = true; if (!active.get()) runCatching { nsd.stopServiceDiscovery(this) } }
        override fun onDiscoveryStopped(type: String) { browsing = false }
        override fun onStartDiscoveryFailed(type: String, error: Int) { Log.w("UDP-RDP","LAN NSD browse failed: $error") }
        override fun onStopDiscoveryFailed(type: String, error: Int) {}
        override fun onServiceLost(info: NsdServiceInfo) { candidates.remove(info.serviceName) }
        override fun onServiceFound(info: NsdServiceInfo) {
            if (!active.get()) return
            val generation=epoch.get()
            runCatching { nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, error: Int) {}
                override fun onServiceResolved(info: NsdServiceInfo) {
                    if (active.get() && epoch.get()==generation) info.host?.let { candidates[info.serviceName]=it }
                }
            }) }
        }
    }
    fun start(lan:Boolean=true, directTarget:InetAddress?=null, directId:String="",directRoute:P2pRoute?=null,lanBinding:P2pRoute?=null) {
        if(!lan && directRoute==null)return
        if (!active.compareAndSet(false,true)) return
        val generation=epoch.incrementAndGet()
        if(lan)runCatching { multicast?.setReferenceCounted(false); multicast?.acquire() }
        if(lan)runCatching {
            if (receiver) nsd.registerService(NsdServiceInfo().apply {
                serviceName = "UDP-RDP " + Build.MODEL
                serviceType = "_udprdp._udp."
                port = Wire.CONTROL
                setAttribute("model", Build.MODEL)
            }, NsdManager.PROTOCOL_DNS_SD, registration)
            else nsd.discoverServices("_udprdp._udp.", NsdManager.PROTOCOL_DNS_SD, listener)
        }
        thread(name="discovery") {
          while(active.get() && epoch.get()==generation) {
            var local:DatagramSocket?=null
            try {
                val s = Wire.socket(Wire.DISCOVERY,if(lan)null else directRoute,directTarget).apply { broadcast=lan;soTimeout=200 }
                // Broadcast reception needs a wildcard bind on some Android stacks.
                // All LAN transmissions use a separate source-bound socket.
                fun lanRoutes():List<P2pRoute> = if(lanBinding!=null)listOf(lanBinding) else LanRoute.candidates(context)
                fun routedToPeer(peer:InetAddress):Boolean=if(lan)lanRoutes().any { it.valid(peer) } else directRoute?.valid(peer)==true
                fun sendLan(route:P2pRoute,target:InetAddress,msg:ByteArray) {
                    runCatching { Wire.socket(route=route).use { tx ->
                        tx.broadcast=true;Wire.send(tx,target,Wire.DISCOVERY,msg)
                    } }.onFailure { Log.d("UDP-RDP","LAN discovery send ${route.interfaceName}: "+it.message) }
                }
                local=s
                if (!active.get() || epoch.get()!=generation) { s.close(); return@thread }
                socket=s
                val msg = Wire.control(if(!lan) "directBeacon" else if(receiver) "beacon" else "discover", "",
                    JSONObject().put("name","UDP-RDP " + Build.MODEL).put("model",Build.MODEL).put("directId",directId))
                var last = 0L
                val data = ByteArray(2048)
                while (active.get() && epoch.get()==generation) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - last >= 1000) {
                        last = now
                        if(!quietWhen()) {
                            if(!lan) {
                                if(receiver && directTarget!=null && routedToPeer(directTarget))runCatching { Wire.send(s,directTarget,Wire.DISCOVERY,msg) }
                            } else {
                                val routes=lanRoutes()
                                routes.forEach { route ->
                                    val targets=runCatching {
                                        NetworkInterface.getByName(route.interfaceName)?.interfaceAddresses.orEmpty()
                                            .filter { it.address==route.local }.mapNotNull { it.broadcast }
                                    }.getOrDefault(emptyList())
                                    targets.forEach { sendLan(route,it,msg) }
                                    if(!receiver)candidates.values.distinct().take(16).filter { route.valid(it) }
                                        .forEach { sendLan(route,it,msg) }
                                }
                            }
                        }
                    }
                    val p = DatagramPacket(data,data.size)
                    try { s.receive(p) } catch (_: SocketTimeoutException) { continue }
                    if(!active.get() || epoch.get()!=generation || quietWhen()) continue
                    val j = Wire.parse(data,p.length) ?: continue
                    if (lan && receiver && j.optString("type") == "discover") lanRoutes().firstOrNull { it.valid(p.address) }?.let { sendLan(it,p.address,msg) }
                    if (!receiver && j.optString("type") == (if(lan)"beacon" else "directBeacon") && routedToPeer(p.address))
                        found(Tv(j.optString("name"),j.optString("model"),p.address.hostAddress ?: continue,j.optString("directId")))
                }
            } catch (e: Exception) {
                if(active.get() && epoch.get()==generation)android.util.Log.w("UDP-RDP","Discovery socket failed; retrying",e)
            } finally {
                local?.close()
                if(socket===local)socket=null
            }
            if(active.get() && epoch.get()==generation)Thread.sleep(750)
          }
        }
    }
    fun stop() {
        active.set(false); epoch.incrementAndGet(); socket?.close(); socket=null; candidates.clear()
        if (registered) runCatching { nsd.unregisterService(registration) }
        if (browsing) runCatching { nsd.stopServiceDiscovery(listener) }
        runCatching { if (multicast?.isHeld == true) multicast.release() }
    }
    companion object {
        fun broadcasts(): Set<InetAddress> = buildSet {
            add(InetAddress.getByName("255.255.255.255"))
            runCatching { NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.name.startsWith("p2p",true) }.flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }.forEach { add(it) } }
        }
        fun ip(): String = runCatching { NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress }.getOrNull() ?: "—"
    }
}
