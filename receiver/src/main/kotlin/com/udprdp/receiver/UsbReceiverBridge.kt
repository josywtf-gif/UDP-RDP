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
    private data class State(val advertise:Boolean,val streaming:Boolean)
    @Volatile private var state=State(false,false)
    private val advertise get()=state.advertise
    private val streaming get()=state.streaming

    @Synchronized fun start() {
        if (runner == null) runner = Runner().also { it.start() }
    }
    fun update(idle: Boolean, usbSession: Boolean) {
        state=State(idle,usbSession)
    }
    @Synchronized fun stop() {
        state=State(false,false)
        val old = runner; runner = null
        old?.stop()
    }
    fun isPeer(address: InetSocketAddress): Boolean =
        address.address.isLoopbackAddress && address.port == runner?.controlPort

    private inner class Runner {
        private val manager = app.getSystemService(UsbManager::class.java)
        private val active = AtomicBoolean(true)
        @Volatile private var host: AdbUsbHost? = null
        @Volatile private var ready = false
        @Volatile var controlPort = -1
        private val channels = ConcurrentHashMap<Int, AdbUsbHost.Stream>()
        private val workers = mutableMapOf<Int, Thread>()
        private var authThread: Thread? = null
        @Volatile private var device: UsbDevice? = null
        private var permissionRequested = false
        private var authAttempted = false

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
                            device = null; permissionRequested = false; authAttempted = false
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
                                    runCatching { manager.requestPermission(selected, pi) }
                                }
                            } else if (host == null && !authAttempted && authThread?.isAlive != true) {
                                authAttempted = true
                                authenticate(selected)
                            }
                        }
                        val h = host
                        if (h != null && ready && !h.alive) {
                            disconnect()
                            authAttempted = false
                            if (streaming && runner === this) lost()
                        } else if (h != null && ready) {
                            maintain(h, UsbTunnel.CONTROL, advertise || streaming, ::control)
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
            authThread = thread(name = "usb-adb-auth", isDaemon = true) {
                var h: AdbUsbHost? = null
                try {
                    h = AdbUsbHost.attach(app, requireNotNull(manager), selected)
                    if (!active.get() || device?.deviceName != selected.deviceName) return@thread
                    host = h
                    h.connect()
                    if (active.get() && host === h) ready = true
                } catch (e: Exception) {
                    if (active.get()) Log.w("UDP-RDP", "ADB USB authorization: "+e.message)
                } finally {
                    if (!ready || host !== h || !active.get()) {
                        h?.close()
                        if (host === h) { host = null; ready = false }
                    }
                }
            }
        }
        private fun wanted(port: Int):Boolean {
            val current=state
            return active.get() && if(port==UsbTunnel.CONTROL)current.advertise || current.streaming else current.streaming
        }
        private fun maintain(h: AdbUsbHost, port: Int, enabled: Boolean, relay: (AdbUsbHost.Stream) -> Unit) {
            if (!enabled) {
                channels.remove(port)?.close()
                return
            }
            if (workers[port]?.isAlive == true) return
            workers[port] = thread(name = "usb-relay-$port", isDaemon = true) {
                while (wanted(port) && h.alive && host === h) {
                    var s: AdbUsbHost.Stream? = null
                    try {
                        s = h.open(port)
                        if (!wanted(port) || host !== h) break
                        channels[port] = s
                        relay(s)
                    } catch (e: Exception) {
                        if (wanted(port) && h.alive) Log.d("UDP-RDP", "USB channel $port: "+e.message)
                    } finally {
                        if (s != null) { channels.remove(port, s); s.close() }
                    }
                    if (wanted(port) && h.alive) Thread.sleep(250)
                }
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
                while (s.alive && streaming) {
                    val m = UsbTunnel.read(input)
                    if (m.type == UsbTunnel.DATAGRAM && m.bytes.isNotEmpty())
                        Wire.send(udp, UsbTunnel.loopback, Wire.AUDIO, m.bytes)
                }
            }
        }
        private fun video(s: AdbUsbHost.Stream) {
            val b = ByteArray(16 * 1024)
            val first = s.input.read(b)
            if (first < 0 || !streaming) return
            // The sender only connects after the TV's decoder-ready ACK.
            // If the decoder generation has already changed, drop this
            // connection rather than carrying old frame bytes into a new one.
            Socket().use { local ->
                UsbTunnel.prepare(local)
                local.connect(InetSocketAddress(UsbTunnel.loopback, Wire.VIDEO), 500)
                val out = local.getOutputStream()
                out.write(b, 0, first)
                while (s.alive && streaming) {
                    val n = s.input.read(b)
                    if (n < 0) break
                    out.write(b, 0, n)
                }
            }
        }
        private fun disconnect() {
            val h = host; host = null; ready = false; controlPort = -1
            h?.close()
            channels.values.toList().forEach { it.close() }
            channels.clear()
        }
        fun stop() {
            if (!active.compareAndSet(true, false)) return
            thread(name = "usb-host-close", isDaemon = true) { disconnect() }
        }
    }
}
