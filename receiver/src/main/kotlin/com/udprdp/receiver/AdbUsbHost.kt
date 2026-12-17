package com.udprdp.receiver

import android.content.Context
import android.hardware.usb.*
import android.util.AtomicFile
import android.util.Base64
import com.udprdp.common.UsbTunnel
import java.io.*
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.*
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import kotlin.concurrent.thread

/** ADB USB host limited to the three application-owned loopback TCP services.
 * No shell commands, input injection, APK installation or changes to Android settings. */
internal class AdbUsbHost(
    private val context: Context,
    private val connection: UsbDeviceConnection,
    private val iface: UsbInterface,
    private val input: UsbEndpoint,
    private val output: UsbEndpoint
) : Closeable {
    companion object {
        private const val CNXN = 0x4e584e43
        private const val AUTH = 0x48545541
        private const val OPEN = 0x4e45504f
        private const val OKAY = 0x59414b4f
        private const val WRTE = 0x45545257
        private const val CLSE = 0x45534c43
        private const val VERSION = 0x01000001
        private const val MAX = 64 * 1024
        fun adbInterface(device: UsbDevice): UsbInterface? =
            (0 until device.interfaceCount).map(device::getInterface).firstOrNull {
                it.interfaceClass == 0xff && it.interfaceSubclass == 0x42 && it.interfaceProtocol == 1 &&
                    endpoint(it, UsbConstants.USB_DIR_IN) != null && endpoint(it, UsbConstants.USB_DIR_OUT) != null
            }
        private fun endpoint(i: UsbInterface, direction: Int): UsbEndpoint? =
            (0 until i.endpointCount).map(i::getEndpoint).firstOrNull {
                it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == direction
            }
        fun attach(context: Context, manager: UsbManager, device: UsbDevice): AdbUsbHost {
            val iface = adbInterface(device) ?: throw IOException("ADB USB interface absent")
            val c = manager.openDevice(device) ?: throw IOException("USB permission or open failed")
            if (!c.claimInterface(iface, false)) { c.close(); throw IOException("ADB USB interface busy") }
            return AdbUsbHost(context.applicationContext, c, iface,
                requireNotNull(endpoint(iface, UsbConstants.USB_DIR_IN)),
                requireNotNull(endpoint(iface, UsbConstants.USB_DIR_OUT)))
        }
    }

    private data class Packet(val cmd: Int, val a: Int, val b: Int, val data: ByteArray)
    private val closed = AtomicBoolean(false)
    val alive get() = !closed.get()
    private val writeLock = Any()
    private val lockTiming=UsbTunnel.Timing()
    private val outTiming=UsbTunnel.Timing()
    private val payloadTiming=UsbTunnel.Timing()
    private val videoAckTiming=UsbTunnel.Timing()
    fun timingSnapshot():String =
        "adbLockPeakUs=${lockTiming.takePeakUs()}; adbOutPeakUs=${outTiming.takePeakUs()}; adbOutActiveUs=${outTiming.activeUs()}; videoPayloadPeakUs=${payloadTiming.takePeakUs()}; videoOkayPeakUs=${videoAckTiming.takePeakUs()}; maxData=$maxData"
    private val txHeader=ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
    private val emptyPayload=ByteArray(0)
    private val rxHeader=ByteArray(24)
    private val streams = ConcurrentHashMap<Int, Stream>()
    private val nextId = AtomicInteger()
    @Volatile private var maxData = 4096
    @Volatile private var version = 0x01000000

    private fun checksum(data: ByteArray): Int = data.sumOf { it.toInt() and 255 }
    private fun send(cmd: Int, a: Int, b: Int, data: ByteArray = emptyPayload) {
        val lockStart=System.nanoTime()
        synchronized(writeLock) {
            lockTiming.recordSince(lockStart)
            check(alive)
            txHeader.clear()
            val h = txHeader.putInt(cmd).putInt(a).putInt(b).putInt(data.size)
                .putInt(if(version>=0x01000001)0 else checksum(data)).putInt(cmd.inv()).array()
            outTiming.begin()
            try {
                writeUsb(h)
                if (data.isNotEmpty()) {
                    writeUsb(data)
                    // The gadget requires a short packet to finish an OUT transfer.
                    if (data.size % output.maxPacketSize == 0 &&
                        connection.bulkTransfer(output, ByteArray(1), 0, 0, 2500) != 0)
                        throw IOException("USB ZLP failed")
                }
            } catch (e: Exception) { close(); throw e }
            finally { outTiming.end() }
        }
    }

    private fun writeUsb(data: ByteArray) {
        var offset = 0
        while (offset < data.size) {
            val n = connection.bulkTransfer(output, data, offset, minOf(16384, data.size-offset), 2500)
            if (n <= 0) throw IOException("USB write failed")
            offset += n
        }
    }

    private fun readUsb(size: Int, idle: Boolean, data:ByteArray=ByteArray(size)): ByteArray? {
        require(data.size==size)
        var offset = 0
        while (offset < size && alive) {
            val n = connection.bulkTransfer(input, data, offset, minOf(16384, size-offset), if (idle && offset == 0) 1000 else 2500)
            if (n <= 0) {
                if (idle && offset == 0) return null
                throw IOException("Incomplete ADB USB packet")
            }
            offset += n
        }
        if (offset != size) throw EOFException()
        return data
    }

    private fun receive(): Packet? {
        val header = readUsb(24, true,rxHeader) ?: return null
        val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.int; val a = b.int; val id = b.int; val size = b.int; val crc = b.int; val magic = b.int
        if (magic != cmd.inv() || size !in 0..MAX) throw IOException("Invalid ADB header")
        val videoPayload=cmd==WRTE && streams[id]?.port==UsbTunnel.VIDEO
        val payloadStart=if(videoPayload)System.nanoTime() else 0L
        val data = try {
            if (size == 0) emptyPayload else requireNotNull(readUsb(size, false))
        } finally { if(videoPayload)payloadTiming.recordSince(payloadStart) }
        if (version == 0x01000000 && cmd != CNXN && !(cmd == AUTH && crc == 0 && VERSION >= 0x01000001) && crc != checksum(data)) throw IOException("ADB checksum mismatch")
        return Packet(cmd, a, id, data)
    }

    /** AUTH runs only once per USB attachment; Android displays its standard RSA prompt. */
    fun connect() {
        val keys = loadKeys()
        send(CNXN, VERSION, MAX, "host::\u0000".toByteArray(Charsets.UTF_8))
        var sentSignature = false
        var sentPublic = false
        val deadline = android.os.SystemClock.elapsedRealtime() + 120_000L
        while (alive && android.os.SystemClock.elapsedRealtime() < deadline) {
            val p = receive() ?: continue
            when (p.cmd) {
                CNXN -> {
                    require(p.b >= 4096) { "Invalid ADB max payload" }
                    version = minOf(VERSION, p.a); maxData = minOf(MAX, p.b)
                    thread(name = "adb-usb-reader", isDaemon = true) { readLoop() }
                    return
                }
                AUTH -> {
                    if (p.a != 1 || p.data.size != 20) throw IOException("Invalid ADB auth token")
                    if (!sentSignature) {
                        val digestInfo = byteArrayOf(0x30,0x21,0x30,0x09,0x06,0x05,0x2b,0x0e,0x03,0x02,0x1a,0x05,0x00,0x04,0x14)
                        val rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding")
                        rsa.init(Cipher.ENCRYPT_MODE, keys.private)
                        send(AUTH, 2, 0, rsa.doFinal(digestInfo + p.data))
                        sentSignature = true
                    } else if (!sentPublic) {
                        send(AUTH, 3, 0, publicKey(keys.public as RSAPublicKey))
                        sentPublic = true
                    } else throw IOException("ADB authorization refused")
                }
                else -> throw IOException("Unexpected ADB handshake")
            }
        }
        throw IOException("ADB authorization timed out")
    }

    private fun loadKeys(): KeyPair {
        val file = AtomicFile(File(context.noBackupFilesDir, "udprdp-usb-rsa"))
        val factory = KeyFactory.getInstance("RSA")
        runCatching {
            DataInputStream(file.openRead()).use { i ->
                val priv = ByteArray(i.readInt().also { require(it in 1..8192) }).also { i.readFully(it) }
                val pub = ByteArray(i.readInt().also { require(it in 1..4096) }).also { i.readFully(it) }
                return KeyPair(factory.generatePublic(X509EncodedKeySpec(pub)), factory.generatePrivate(PKCS8EncodedKeySpec(priv)))
            }
        }
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val out = file.startWrite()
        try {
            val d = DataOutputStream(out)
            d.writeInt(pair.private.encoded.size); d.write(pair.private.encoded)
            d.writeInt(pair.public.encoded.size); d.write(pair.public.encoded); d.flush()
            file.finishWrite(out)
        } catch (e: Exception) { file.failWrite(out); throw e }
        return pair
    }

    private fun publicKey(key: RSAPublicKey): ByteArray {
        val radix = BigInteger.ONE.shiftLeft(32)
        val n = key.modulus
        val n0 = n.mod(radix).modInverse(radix).negate().mod(radix).toInt()
        fun little(x: BigInteger) = ByteArray(256) { i -> x.shiftRight(i*8).toByte() }
        val raw = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(64).putInt(n0).put(little(n))
            .put(little(BigInteger.ONE.shiftLeft(4096).mod(n))).putInt(key.publicExponent.toInt()).array()
        return (Base64.encodeToString(raw, Base64.NO_WRAP) + " UDP-RDP@AndroidTV\u0000").toByteArray(Charsets.UTF_8)
    }

    fun open(port: Int): Stream {
        require(port in 50004..50006)
        val local = nextId.incrementAndGet()
        val s = Stream(local,port)
        streams[local] = s
        try {
            send(OPEN, local, 0, ("tcp:" + port + "\u0000").toByteArray(Charsets.UTF_8))
            if (!s.opened.await(2500, TimeUnit.MILLISECONDS) || !s.alive || s.remote == 0)
                throw IOException("USB application service unavailable")
            return s
        } catch (e: Exception) { s.close(); throw e }
    }

    private fun readLoop() {
        try {
            while (alive) {
                val p = receive() ?: continue
                val s = streams[p.b]
                when (p.cmd) {
                    OKAY -> {
                        // OPEN may time out just before adbd sends OKAY. Close
                        // that orphan remote stream instead of leaking a relay.
                        if(s==null || !s.acceptOkay(p.a)) {
                            if(p.a!=0)send(CLSE,p.b,p.a)
                        }
                    }
                    WRTE -> if (s != null && p.a == s.remote && s.alive) {
                        if (!s.incoming.offer(p.data)) s.close()
                    } else send(CLSE, p.b, p.a)
                    CLSE -> if (s != null) s.closeFromPeer(p.a)
                    OPEN -> send(CLSE, 0, p.a) // never accept arbitrary remote services
                }
            }
        } catch (e: Exception) {
            if (alive) android.util.Log.w("UDP-RDP", "ADB USB disconnected", e)
        } finally { close() }
    }

    inner class Stream(private val local: Int, val port:Int) : Closeable {
        @Volatile internal var remote = 0
        internal val opened = CountDownLatch(1)
        internal val ack = Semaphore(0)
        internal val incoming = ArrayBlockingQueue<ByteArray>(1)
        private val ended = AtomicBoolean(false)
        private val stateLock=Any()
        val alive get() = !ended.get() && this@AdbUsbHost.alive

        internal fun acceptOkay(id:Int):Boolean=synchronized(stateLock) {
            if(!alive || id==0)return@synchronized false
            if(remote==0){remote=id;opened.countDown();true}
            else if(remote==id){ack.release();true}
            else false
        }

        // The reader allocates a separate array for each WRTE. Return ownership
        // to the single consumer, granting the next credit only on dequeue.
        private fun takeChunk():ByteArray? {
            while(alive || incoming.isNotEmpty()) {
                val chunk=incoming.poll(250,TimeUnit.MILLISECONDS) ?: continue
                if(alive) {
                    val video=port==UsbTunnel.VIDEO
                    val start=if(video)System.nanoTime() else 0L
                    try { send(OKAY,local,remote) }
                    finally { if(video)videoAckTiming.recordSince(start) }
                }
                if(chunk.isNotEmpty())return chunk
            }
            return null
        }

        fun takeVideoChunk():ByteArray? {
            check(port==UsbTunnel.VIDEO)
            return takeChunk()
        }

        val input: InputStream = object : InputStream() {
            private var chunk = ByteArray(0)
            private var at = 0
            private fun ensureChunk():Boolean {
                if(at==chunk.size) {
                    chunk=takeChunk() ?: return false
                    at=0
                }
                return true
            }
            override fun read():Int=if(ensureChunk())chunk[at++].toInt() and 255 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (off<0 || len<0 || off>b.size-len)throw IndexOutOfBoundsException()
                if (len == 0) return 0
                if(!ensureChunk())return -1
                val n = minOf(len, chunk.size-at)
                chunk.copyInto(b, off, at, at+n); at += n
                return n
            }
            override fun close() = this@Stream.close()
        }
        val output: OutputStream = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            @Synchronized override fun write(b: ByteArray, off: Int, len: Int) {
                var at = off
                while (at < off+len) {
                    if (!alive) throw EOFException()
                    // Avoid exact endpoint multiples when possible, keeping OUT short.
                    var n = minOf(maxData, off+len-at)
                    if (n > 1 && n % this@AdbUsbHost.output.maxPacketSize == 0) n--
                    send(WRTE, local, remote, b.copyOfRange(at, at+n))
                    if (!ack.tryAcquire(2500, TimeUnit.MILLISECONDS) || !alive) {
                        close(); throw IOException("ADB flow-control timeout")
                    }
                    at += n
                }
            }
            override fun close() = this@Stream.close()
        }
        internal fun closeFromPeer(id: Int) {
            val target=synchronized(stateLock) {
                if(id!=0 && remote!=0 && remote!=id)return
                if(!ended.compareAndSet(false,true))return
                streams.remove(local,this);opened.countDown();ack.release()
                if(remote!=0)remote else id
            }
            if(this@AdbUsbHost.alive && target!=0)runCatching { send(CLSE,local,target) }
        }
        override fun close() = closeFromPeer(0)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // close the USB descriptor before waking blocked stream readers/writers
        runCatching { connection.releaseInterface(iface) }
        runCatching { connection.close() }
        streams.values.toList().forEach { it.close() }
        streams.clear()
    }
}
