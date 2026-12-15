package com.udprdp.receiver

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.udprdp.common.*
import java.io.*
import java.net.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** USB discovery runs independently from Wi-Fi / Wi-Fi Direct. Only a
 * confirmed USB session starts the audio/video relays. No network routing changes. */
internal class UsbReceiverBridge(context: Context, private val lost: () -> Unit) {
    private val app = context.applicationContext
    @Volatile private var runner: Runner? = null
    private data class State(val advertise:Boolean,val streaming:Boolean,val keepControl:Boolean=false)
    @Volatile private var state=State(false,false)
    private val advertise get()=state.advertise
    private val streaming get()=state.streaming

    @Synchronized fun start() {
        if (runner == null) { val next=Runner();runner=next;next.start() }
    }
    @Synchronized fun update(idle: Boolean, usbSession: Boolean, keepControl:Boolean=false) {
        state=State(idle,usbSession,keepControl)
    }
    @Synchronized fun mediaIdle():Boolean = runner?.mediaIdle()!=false
    @Synchronized fun abortMedia() { runner?.abortMedia() }
    @Synchronized fun stop() {
        state=State(false,false)
        val old = runner; runner = null
        old?.stop()
    }
    fun videoTiming():String?=runner?.videoTiming()

    fun isPeer(address: InetSocketAddress): Boolean =
        address.address.isLoopbackAddress && address.port == runner?.controlPort

    private inner class Runner {
        private val manager = app.getSystemService(UsbManager::class.java)
        private val active = AtomicBoolean(true)
        private val hostLock=Any()
        private var hostEpoch=0L // hostLock
        @Volatile private var disconnecting=false
        @Volatile private var host: AdbUsbHost? = null
        @Volatile private var ready = false
        @Volatile var controlPort = -1
        private val channels = ConcurrentHashMap<Int, AdbUsbHost.Stream>()
        private val workers = ConcurrentHashMap<Int, Thread>()
        @Volatile private var videoLocal:Socket?=null
        private val videoWriteTiming=UsbTunnel.Timing()
        fun videoTiming():String?=host?.let {
            "localWritePeakUs=${videoWriteTiming.takePeakUs()}; localWriteActiveUs=${videoWriteTiming.activeUs()}; "+it.timingSnapshot()
        }
        private val aborting=AtomicBoolean(false)
        fun abortMedia() {
            if(aborting.compareAndSet(false,true))thread(name="usb-media-abort",isDaemon=true) {
                try { disconnect() } finally { aborting.set(false) }
            }
        }
        fun mediaIdle() = workers[UsbTunnel.AUDIO]?.isAlive!=true && workers[UsbTunnel.VIDEO]?.isAlive!=true
        private var authThread: Thread? = null
        @Volatile private var device: UsbDevice? = null
        private var permissionRequested = false
        @Volatile private var nextAuthAt = 0L

        fun start() {
            if (manager == null) return
            thread(name = "usb-host-supervisor", isDaemon = true) {
                try {
                    while (active.get()) {
                        val devices = manager.deviceList.values
                            .filter { AdbUsbHost.adbInterface(it) != null }.sortedBy { it.deviceName }
                        val current = device
                        if (current != null && devices.none { it.deviceName == current.deviceName }) {
                            disconnect()
                            device = null; permissionRequested = false; nextAuthAt = 0L
                            if (streaming && runner === this) lost()
                        }
                        if (device == null) device = devices.firstOrNull()
                        val selected = device
                        if (selected != null && (advertise || streaming)) {
                            if (!manager.hasPermission(selected)) {
                                if (!permissionRequested) {
                                    permissionRequested = true
                                    val pi = PendingIntent.getBroadcast(app, selected.deviceId,
                                        Intent(app.packageName + ".USB_PERMISSION").setPackage(app.packageName),
                                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                                    runCatching { manager.requestPermission(selected, pi) }.onFailure {
                                        permissionRequested = false
                                        Log.w("UDP-RDP", "USB permission request failed", it)
                                    }
                                }
                            } else if (host == null && !disconnecting && !aborting.get() && SystemClock.elapsedRealtime() >= nextAuthAt && authThread?.isAlive != true) {
                                nextAuthAt = SystemClock.elapsedRealtime() + 5000L
                                authenticate(selected)
                            }
                        }
                        val h = host
                        if (h != null && ready && !h.alive) {
                            if(disconnect(h)) {
                                nextAuthAt = 0L
                                if (streaming && runner === this) lost()
                            }
                        } else if (h != null && ready) {
                            maintain(h, UsbTunnel.CONTROL, advertise || streaming || state.keepControl, ::control)
                            maintain(h, UsbTunnel.AUDIO, streaming, ::audio)
                            maintain(h, UsbTunnel.VIDEO, streaming, ::video)
                        }
                        Thread.sleep(if(streaming)250 else 500)
                    }
                } catch (e: Exception) {
                    if (active.get()) Log.w("UDP-RDP", "USB discovery stopped", e)
                } finally { disconnect() }
            }
        }

        private fun authenticate(selected: UsbDevice) {
            val epoch=synchronized(hostLock) {
                if(disconnecting || !active.get() || host!=null)return
                ++hostEpoch
            }
            authThread = thread(name = "usb-adb-auth", isDaemon = true) {
                var h: AdbUsbHost? = null
                var accepted=false
                try {
                    val candidate=AdbUsbHost.attach(app, requireNotNull(manager), selected)
                    h=candidate
                    synchronized(hostLock) {
                        if(!active.get() || disconnecting || hostEpoch!=epoch ||
                            device?.deviceName!=selected.deviceName || host!=null)return@thread
                        host=candidate
                    }
                    candidate.connect()
                    synchronized(hostLock) {
                        if(active.get() && hostEpoch==epoch && host===candidate && !disconnecting) {
                            ready=true;accepted=true
                        }
                    }
                    if(accepted)Log.i("UDP-RDP","ADB USB authorized: "+selected.deviceName)
                } catch (e: Exception) {
                    if (active.get()) Log.w("UDP-RDP", "ADB USB authorization: "+e.message)
                } finally {
                    if(!accepted) {
                        h?.close()
                        synchronized(hostLock) {
                            if(hostEpoch==epoch) {
                                if(host===h){host=null;ready=false}
                                nextAuthAt=SystemClock.elapsedRealtime()+5000L
                            }
                        }
                    }
                }
            }
        }
        private fun wanted(port: Int):Boolean {
            val current=state
            return active.get() && runner===this && if(port==UsbTunnel.CONTROL)current.advertise || current.streaming || current.keepControl else current.streaming
        }
        private fun maintain(h: AdbUsbHost, port: Int, enabled: Boolean, relay: (AdbUsbHost.Stream) -> Unit) {
            if (!enabled || !wanted(port)) {
                if(port==UsbTunnel.VIDEO)runCatching { videoLocal?.close() }
                channels.remove(port)?.close()
                return
            }
            synchronized(this@UsbReceiverBridge) {
                if(!wanted(port) || workers[port]?.isAlive==true)return
                val worker=thread(name = "usb-relay-$port", isDaemon = true,start=false) {
                while (wanted(port) && h.alive && host === h) {
                    var s: AdbUsbHost.Stream? = null
                    try {
                        s = h.open(port)
                        if (!wanted(port) || host !== h) break
                        val channel=s
                        synchronized(hostLock) {
                            if(disconnecting || !wanted(port) || host!==h)return@synchronized
                            channels[port]=channel
                        }
                        if(channels[port]!==channel || !wanted(port) || host!==h)break
                        relay(channel)
                    } catch (e: Exception) {
                        if (wanted(port) && h.alive) Log.d("UDP-RDP", "USB channel $port: "+e.message)
                    } finally {
                        if (s != null) { channels.remove(port, s); s.close() }
                    }
                    if (wanted(port) && h.alive) Thread.sleep(if(port==UsbTunnel.VIDEO)50L else 250L)
                }
                }
                workers[port]=worker;worker.start()
            }
        }

        private fun control(s: AdbUsbHost.Stream) {
            UsbTunnel.udp().use { udp ->
                controlPort = udp.localPort
                val output = DataOutputStream(s.output)
                val input = DataInputStream(s.input)
                val reader = thread(name = "usb-tv-control-read", isDaemon = true) {
                    try {
                        while (s.alive && wanted(UsbTunnel.CONTROL)) {
                            val m = UsbTunnel.read(input)
                            if (m.type == UsbTunnel.DATAGRAM && m.bytes.isNotEmpty())
                                Wire.send(udp, UsbTunnel.loopback, Wire.CONTROL, m.bytes)
                        }
                    } catch (_: Exception) {}
                    finally { udp.close(); s.close() }
                }
                try {
                    val b = ByteArray(UsbTunnel.MAX_DATAGRAM)
                    val p = DatagramPacket(b, b.size)
                    var last = 0L
                    var wasBusy = false
                    val name = ("UDP-RDP " + Build.MODEL).take(120).toByteArray(Charsets.UTF_8)
                    while (s.alive && wanted(UsbTunnel.CONTROL)) {
                        val now = SystemClock.elapsedRealtime()
                        val idle=advertise && !streaming
                        if (idle && (now-last>=700 || wasBusy)) {
                            UsbTunnel.write(output, UsbTunnel.BEACON,name)
                            last=now;wasBusy=false
                        } else if(!idle && !wasBusy) {
                            UsbTunnel.write(output, UsbTunnel.BUSY,ByteArray(0));wasBusy=true
                        }
                        p.length = b.size
                        try { udp.receive(p) } catch (_: SocketTimeoutException) { continue }
                        if (p.address.isLoopbackAddress && Wire.parse(b, p.length) != null)
                            UsbTunnel.write(output, UsbTunnel.DATAGRAM, b, p.length)
                    }
                } finally { controlPort = -1; udp.close(); s.close(); reader.join(500) }
            }
        }
        private fun audio(s: AdbUsbHost.Stream) {
            UsbTunnel.udp().use { udp ->
                val input = DataInputStream(s.input)
                val scratch=ByteArray(UsbTunnel.MAX_DATAGRAM)
                val packet=DatagramPacket(scratch,0,UsbTunnel.loopback,Wire.AUDIO)
                while (s.alive && streaming) {
                    val size=UsbTunnel.readDatagram(input,scratch)
                    packet.length=size
                    udp.send(packet)
                }
            }
        }
        private fun video(s: AdbUsbHost.Stream) {
            fun current() = wanted(UsbTunnel.VIDEO) && !disconnecting &&
                host?.alive==true && channels[UsbTunnel.VIDEO]===s
            val b = ByteArray(64 * 1024)
            val first = s.input.read(b)
            if (first < 0 || !current()) return
            // The sender only connects after the TV's decoder-ready ACK.
            // Publish the socket under the existing host lock so disconnect
            // cannot miss a local socket belonging to an obsolete channel.
            Socket().use { local ->
                synchronized(hostLock) {
                    if(!current())return
                    videoLocal=local
                }
                try {
                    if(!current())return
                    UsbTunnel.prepare(local)
                    local.connect(InetSocketAddress(UsbTunnel.loopback, Wire.VIDEO), 500)
                    // Peer CLSE may arrive while the final WRTE is still buffered.
                    // Drain through InputStream EOF, not the ADB alive flag;
                    // local session/host cancellation still wins.
                    UsbTunnel.relayVideo(s.input,local.getOutputStream(),b,first,videoWriteTiming,::current)
                } finally { synchronized(hostLock) { if(videoLocal===local)videoLocal=null } }
            }
        }
        private fun disconnect(expected:AdbUsbHost?=null):Boolean {
            val old=synchronized(hostLock) {
                if(disconnecting || (expected!=null && host!==expected))return false
                disconnecting=true;hostEpoch++
                val h=host
                host=null;ready=false;controlPort=-1
                val relays=channels.values.toList()
                channels.clear()
                Triple(h,videoLocal,relays)
            }
            try {
                runCatching { old.second?.close() }
                old.first?.close()
                old.third.forEach { it.close() }
            } finally { synchronized(hostLock) { disconnecting=false } }
            return true
        }
        fun stop() {
            if (!active.compareAndSet(true, false)) return
            thread(name = "usb-host-close", isDaemon = true) { disconnect() }
        }
    }
}
