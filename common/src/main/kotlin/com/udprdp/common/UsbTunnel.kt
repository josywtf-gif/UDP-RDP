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
    val loopback: InetAddress get() = InetAddress.getByName(HOST)
    fun tcpListener(port: Int) = ServerSocket().apply {
        reuseAddress = true; bind(InetSocketAddress(loopback, port), 1)
    }
    /** ADB video relays exactly one TCP byte stream. Refuse a second client
     * rather than letting it connect to an obsolete, unserviced backlog. */
    fun acceptSingle(server: ServerSocket): Socket = server.use { it.accept() }
    fun udp(port: Int = 0) = DatagramSocket(null).apply {
        bind(InetSocketAddress(loopback, port)); soTimeout = 250
    }
    fun prepare(socket: Socket) {
        socket.tcpNoDelay = true
        socket.sendBufferSize = 32 * 1024
        socket.receiveBufferSize = 32 * 1024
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