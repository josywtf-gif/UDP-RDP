package com.udprdp.sender

import android.os.SystemClock
import android.util.Log
import com.udprdp.common.*
import java.io.*
import java.net.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** adbd forwards the TV's three logical streams to loopback only. The encoder,
 * negotiation, audio capture and normal Wi-Fi sockets remain unchanged. */
internal object UsbSenderBridge {
    private var foreground = false
    private var retained = false
    @Volatile private var retainedConnection: String? = null
    private var lease = 0L
    @Volatile private var runner: Runner? = null

    @Synchronized fun activity(visible: Boolean) { foreground = visible; reconcile() }
    @Synchronized fun stream(active: Boolean, connectionId: String? = null):Long {
        require(!active || connectionId!=null)
        lease++;retained=active;retainedConnection=if(active)connectionId else null;reconcile();return lease
    }
    @Synchronized fun release(token:Long) { if(lease==token){lease++;retained=false;retainedConnection=null;reconcile()} }

    private fun reconcile() {
        if (foreground || retained) {
            if (runner == null) runner = Runner().also { it.start() }
        } else {
            val old = runner; runner = null; old?.close()
        }
    }

    fun availableTv(): Tv? {
        val r = runner ?: return null
        val tv = r.tv ?: return null
        return tv.takeIf { SystemClock.elapsedRealtime() - r.lastBeacon < 2500L }
    }

    fun connectionId(): String? = runner?.controlId
    fun videoListenerReady():Boolean = runner?.let { it.videoAcceptReady || it.videoConnected }==true
    fun videoAcceptReady():Boolean = runner?.let {
        it.controlId!=null && retainedConnection==it.controlId && it.videoAcceptReady
    }==true

    fun videoTiming():String?=runner?.videoTiming()
    private fun Runner.videoTiming():String =
        "remoteWritePeakUs=${videoWriteTiming.takePeakUs()}; remoteWriteActiveUs=${videoWriteTiming.activeUs()}"

    fun advertisedConnectionId(): String? {
        val id=connectionId() ?: return null
        return id.takeIf { availableTv()!=null && connectionId()==id }
    }

    private class Runner : Closeable {
        private val alive = AtomicBoolean(true)
        private val resources = ConcurrentHashMap.newKeySet<Closeable>()
        @Volatile var tv: Tv? = null
        @Volatile var lastBeacon = 0L
        @Volatile var controlId: String? = null
        @Volatile private var videoListener:ServerSocket?=null
        val videoAcceptReady get()=videoListener?.isClosed==false
        @Volatile var videoConnected=false
        val videoWriteTiming=UsbTunnel.Timing()

        private fun <T : Closeable> track(c: T): T {
            resources.add(c)
            if (!alive.get()) { forget(c); throw EOFException() }
            return c
        }
        private fun forget(c: Closeable) { resources.remove(c); runCatching { c.close() } }
        fun start() {
            listen(UsbTunnel.CONTROL, ::control)
            listen(UsbTunnel.AUDIO, ::audio)
            listen(UsbTunnel.VIDEO, ::video)
        }
        private fun listen(port: Int, handler: (Socket) -> Unit) {
            thread(name = "usb-listen-$port", isDaemon = true) {
                while (alive.get()) {
                    try {
                        val server = track(UsbTunnel.tcpListener(port))
                        try {
                            while (alive.get()) {
                                val remote = track(server.accept())
                                try { UsbTunnel.prepare(remote); handler(remote) }
                                catch (e: Exception) {
                                    if (alive.get()) Log.d("UDP-RDP", "USB channel $port closed: "+e.message)
                                } finally { forget(remote) }
                            }
                        } finally { forget(server) }
                    } catch (e: Exception) {
                        if (alive.get()) { Log.w("UDP-RDP", "USB listener $port", e); Thread.sleep(500) }
                    }
                }
            }
        }

        private fun control(remote: Socket) {
            val udp = track(UsbTunnel.udp(Wire.CONTROL))
            val input = DataInputStream(remote.getInputStream())
            val output = DataOutputStream(remote.getOutputStream())
            val peer = java.util.concurrent.atomic.AtomicReference<InetSocketAddress?>()
            val negotiation = java.util.concurrent.atomic.AtomicReference<Pair<String,InetSocketAddress>?>()
            val open = AtomicBoolean(true)
            val id=java.util.UUID.randomUUID().toString()
            controlId = id
            val reader = thread(name = "usb-control-read", isDaemon = true) {
                try {
                    while (alive.get() && open.get()) {
                        val m = UsbTunnel.read(input)
                        when (m.type) {
                            UsbTunnel.BEACON -> {
                                val name = m.bytes.toString(Charsets.UTF_8).take(120)
                                if (name.isNotBlank()) {
                                    tv = Tv(name, "ADB USB", UsbTunnel.HOST)
                                    lastBeacon = SystemClock.elapsedRealtime()
                                }
                            }
                            UsbTunnel.BUSY -> { tv = null; lastBeacon = 0L }
                            UsbTunnel.DATAGRAM -> if(retainedConnection==id && m.bytes.isNotEmpty()) {
                                val reply=Wire.parse(m.bytes,m.bytes.size)
                                val destination=if(reply?.optString("type")=="capabilitiesAck")
                                    negotiation.get()?.takeIf { it.first==reply.optString("nonce") }?.second
                                else peer.get()
                                destination?.let { Wire.send(udp,it.address,it.port,m.bytes) }
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally { controlId=null;open.set(false); forget(udp); forget(remote) }
            }
            try {
                val b = ByteArray(UsbTunnel.MAX_DATAGRAM)
                val p = DatagramPacket(b, b.size)
                while (alive.get() && open.get()) {
                    p.length = b.size
                    try { udp.receive(p) } catch (_: SocketTimeoutException) { continue }
                    if (!p.address.isLoopbackAddress || retainedConnection!=id) continue
                    val j = Wire.parse(b, p.length) ?: continue
                    val type=j.optString("type")
                    val endpoint=InetSocketAddress(p.address,p.port)
                    if(!UsbTunnel.allowsSenderControl(type,peer.get()==endpoint))continue
                    if(type=="capabilities")negotiation.set(j.optString("nonce") to endpoint)
                    else if(type!="ltrAck")peer.set(endpoint)
                    UsbTunnel.write(output, UsbTunnel.DATAGRAM, b, p.length)
                }
            } finally {
                open.set(false); controlId = null; tv = null; lastBeacon = 0
                forget(udp); forget(remote); reader.join(500)
            }
        }

        /** A remote EOF cancels the UDP receive/accept even with no game audio or video. */
        private fun watchRemote(remote: Socket, local: Closeable, accepted: java.util.concurrent.atomic.AtomicReference<Socket?>?=null) = thread(name = "usb-channel-watch", isDaemon = true) {
            try { while (remote.getInputStream().read() != -1) {} }
            catch (_: Exception) {}
            finally { forget(remote); forget(local); accepted?.getAndSet(null)?.let(::forget) }
        }

        private fun audio(remote: Socket) {
            if(controlId==null || retainedConnection!=controlId)return
            val udp = track(UsbTunnel.udp(Wire.AUDIO))
            val watcher = watchRemote(remote, udp)
            try {
                val out = DataOutputStream(remote.getOutputStream())
                val bytes = ByteArray(UsbTunnel.MAX_DATAGRAM)
                val envelope=ByteArray(bytes.size+3)
                val packet = DatagramPacket(bytes, bytes.size)
                while (alive.get() && !remote.isClosed) {
                    packet.length = bytes.size
                    try { udp.receive(packet) } catch (_: SocketTimeoutException) { continue }
                    if (packet.address.isLoopbackAddress) UsbTunnel.write(out, UsbTunnel.DATAGRAM, bytes, packet.length,envelope)
                }
            } finally { forget(udp); forget(remote); watcher.join(500) }
        }

        private fun video(remote: Socket) {
            if(controlId==null || retainedConnection!=controlId)return
            // The existing native TCP encoder connects here. One native
            // connection per ADB stream; decoder generations never mix.
            val server = track(UsbTunnel.tcpListener(Wire.VIDEO, videoIngress = true))
            val accepted=java.util.concurrent.atomic.AtomicReference<Socket?>()
            val watcher = watchRemote(remote, server, accepted)
            try {
                videoListener=server
                val local = try { track(UsbTunnel.acceptSingle(server)).also { videoConnected=true } }
                    finally { videoListener=null;forget(server) }
                try {
                    accepted.set(local)
                    if(remote.isClosed)return
                    UsbTunnel.prepare(local);local.soTimeout=250
                    val input = local.getInputStream()
                    val output = remote.getOutputStream()
                    val buffer = ByteArray(64 * 1024)
                    while (alive.get() && !remote.isClosed) {
                        val n = try { input.read(buffer) } catch (_: SocketTimeoutException) { continue }
                        if (n < 0) break
                        videoWriteTiming.begin()
                        try { output.write(buffer, 0, n) } finally { videoWriteTiming.end() }
                    }
                } finally { accepted.set(null);videoConnected=false;forget(local) }
            } finally { videoListener=null;videoConnected=false;forget(server); forget(remote); watcher.join(500) }
        }
        override fun close() {
            if (!alive.compareAndSet(true, false)) return
            tv = null; controlId = null; videoListener=null;videoConnected=false
            resources.toList().forEach(::forget)
        }
    }
}
