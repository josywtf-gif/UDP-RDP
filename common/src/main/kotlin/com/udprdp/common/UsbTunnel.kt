package com.udprdp.common

import java.io.*
import java.net.*

/** Only loopback endpoints are used: adbd opens these TCP services over USB. */
object UsbTunnel {
    const val HOST = "127.0.0.1"
    const val CONTROL = 50004
    const val AUDIO = 50005
    const val VIDEO = 50006
    const val BEACON = 1
    const val DATAGRAM = 2
    const val BUSY = 3
    const val MAX_DATAGRAM = 4096
    /** Sender control allowlist. An LTR ACK belongs to an established
     * session endpoint and must never establish or redirect the relay. */
    fun allowsSenderControl(type: String, currentPeer: Boolean): Boolean = when(type) {
        "capabilities", "start", "probe", "stop" -> true
        "ltrAck" -> currentPeer
        else -> false
    }
    private const val SOCKET_BUFFER_BYTES = 32 * 1024
    val loopback: InetAddress get() = InetAddress.getByName(HOST)
    fun tcpListener(port: Int, videoIngress: Boolean = false) = ServerSocket().apply {
        reuseAddress = true
        // The native sender can write immediately after connect. Set the
        // existing receive-buffer target before TCP negotiates its window.
        if (videoIngress) receiveBufferSize = SOCKET_BUFFER_BYTES
        bind(InetSocketAddress(loopback, port), 1)
    }
    /** ADB video relays exactly one TCP byte stream. Refuse a second client
     * rather than letting it connect to an obsolete, unserviced backlog. */
    fun acceptSingle(server: ServerSocket): Socket = server.use { it.accept() }
    fun udp(port: Int = 0) = DatagramSocket(null).apply {
        bind(InetSocketAddress(loopback, port)); soTimeout = 250
    }
    fun prepare(socket: Socket) {
        socket.tcpNoDelay = true
        socket.sendBufferSize = SOCKET_BUFFER_BYTES
        socket.receiveBufferSize = SOCKET_BUFFER_BYTES
    }
    /** USB diagnostic peak only; no buffering or change to flow control.
     * recordUs is multi-writer; begin/end and activeUs are single-worker. */
    class Timing {
        private val peak=java.util.concurrent.atomic.AtomicLong(-1)
        @Volatile private var sinceNs=0L
        fun recordUs(us:Long) {
            var old=peak.get()
            while(us>old && !peak.compareAndSet(old,us))old=peak.get()
        }
        fun recordSince(startNs:Long) = recordUs(((System.nanoTime()-startNs)/1000L).coerceAtLeast(0))
        fun begin() { sinceNs=System.nanoTime() }
        fun end() { val start=sinceNs;if(start!=0L)recordSince(start);sinceNs=0L }
        fun takePeakUs():Long=peak.getAndSet(-1)
        fun activeUs():Long { val start=sinceNs;return if(start!=0L)((System.nanoTime()-start)/1000L).coerceAtLeast(0) else -1 }
    }
    /** Relay the already-read prefix and remaining bytes to EOF, unless the
     * owning USB session/channel has been cancelled. Reuse the caller's scratch. */
    fun relayVideo(input:InputStream,output:OutputStream,scratch:ByteArray,first:Int,
                   timing:Timing,current:()->Boolean) {
        var n=first
        while(n>=0 && current()) {
            if(n>0) {
                timing.begin()
                try { output.write(scratch,0,n) } finally { timing.end() }
            }
            if(!current())return
            n=input.read(scratch)
        }
    }
    data class Message(val type: Int, val bytes: ByteArray)
    fun read(input: DataInputStream): Message {
        val type = input.readUnsignedByte()
        val n = input.readUnsignedShort()
        require(type in BEACON..BUSY && n <= MAX_DATAGRAM)
        val b = ByteArray(n); input.readFully(b)
        return Message(type, b)
    }
    /** Hot-path reader: the caller owns the scratch and consumes it before the next read. */
    fun readDatagram(input:DataInputStream,scratch:ByteArray):Int {
        val type=input.readUnsignedByte()
        val n=input.readUnsignedShort()
        require(type==DATAGRAM && n in 1..minOf(MAX_DATAGRAM,scratch.size))
        input.readFully(scratch,0,n)
        return n
    }
    fun write(output: DataOutputStream, type: Int, data: ByteArray, length: Int = data.size, scratch:ByteArray?=null) {
        require(type in BEACON..BUSY && length in 0..minOf(data.size, MAX_DATAGRAM))
        // One contiguous write avoids three separate ADB round trips per datagram.
        val packet = scratch?.also { require(it.size>=length+3) } ?: ByteArray(length+3)
        packet[0] = type.toByte(); packet[1] = (length shr 8).toByte(); packet[2] = length.toByte()
        data.copyInto(packet, 3, 0, length)
        synchronized(output) { output.write(packet,0,length+3) }
    }
}