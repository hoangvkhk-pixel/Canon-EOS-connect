package com.cameraconnect.ptp

import android.hardware.usb.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

class PtpException(val code: Int, msg: String) : IOException(msg)

/** One USB PTP session. Not thread-safe: serialize calls (the ViewModel holds a Mutex). */
class PtpConnection(private val manager: UsbManager, private val device: UsbDevice) : AutoCloseable {
    private var conn: UsbDeviceConnection? = null
    private lateinit var iface: UsbInterface
    private lateinit var epIn: UsbEndpoint
    private lateinit var epOut: UsbEndpoint
    private var txId = 0
    private val readBuf = ByteArray(65536)

    fun open() {
        iface = (0 until device.interfaceCount).map(device::getInterface)
            .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE }
            ?: throw IOException("No PTP interface on this device")
        val eps = (0 until iface.endpointCount).map(iface::getEndpoint)
        epIn = eps.first { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_IN }
        epOut = eps.first { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == UsbConstants.USB_DIR_OUT }
        val c = manager.openDevice(device) ?: throw IOException("Cannot open USB device (permission?)")
        if (!c.claimInterface(iface, true)) { c.close(); throw IOException("Cannot claim PTP interface") }
        conn = c
        try { transact(Ptp.OP_OPEN_SESSION, intArrayOf(1)) }
        catch (e: PtpException) { if (e.code != 0x201E) throw e } // 0x201E = session already open (after an aborted transfer)
    }

    /** Drop the link without a PTP close; used to cancel a transfer in flight. */
    fun abort() { conn?.releaseInterface(iface); conn?.close(); conn = null }

    /** Set when a transfer died midway: leftover bytes may still be in the pipe and must be drained before the next command. */
    @Volatile private var dirty = false
    var logger: ((String) -> Unit)? = null
    private val retryable = setOf(Ptp.OP_GET_DEVICE_INFO, Ptp.OP_GET_STORAGE_IDS, Ptp.OP_GET_OBJECT_HANDLES, Ptp.OP_GET_OBJECT_INFO,
        Ptp.OP_GET_THUMB, 0x9116, 0x9153, 0x9127)

    private fun resync() {
        val c = conn ?: return
        var spins = 0
        while (spins++ < 200 && c.bulkTransfer(epIn, readBuf, readBuf.size, 150) > 0) { /* discard stale data */ }
        dirty = false
    }

    /** Runs one PTP transaction. Data-in payload goes to [sink] if given, else is returned. */
    fun transact(op: Int, params: IntArray = IntArray(0), sink: OutputStream? = null, dataOut: ByteArray? = null): ByteArray =
        try { transactOnce(op, params, sink, dataOut) }
        catch (e: IOException) {
            if (e !is PtpException) dirty = true
            if (e !is PtpException && sink == null && op in retryable) {   // read-only command: safe to ask again once
                logger?.invoke("USB error on 0x%X (%s), retrying".format(op, e.message))
                transactOnce(op, params, sink, dataOut)
            } else throw e
        }

    private fun transactOnce(op: Int, params: IntArray, sink: OutputStream?, dataOut: ByteArray?): ByteArray {
        val c = conn ?: throw IOException("Not connected")
        if (dirty) resync()
        val tx = if (op == Ptp.OP_OPEN_SESSION) 0 else ++txId
        val cmd = Ptp.container(Ptp.CONTAINER_COMMAND, op, tx, params)
        if (c.bulkTransfer(epOut, cmd, cmd.size, 5000) < 0) throw IOException("USB write failed")
        if (dataOut != null) {   // data-out phase (vendor "set property" commands)
            val d = Ptp.container(Ptp.CONTAINER_DATA, op, tx, payload = dataOut)
            if (c.bulkTransfer(epOut, d, d.size, 5000) < 0) throw IOException("USB write failed")
        }

        val out = sink ?: ByteArrayOutputStream()
        var remaining = 0L
        var unknownLen = false
        while (true) {
            val n = c.bulkTransfer(epIn, readBuf, readBuf.size, 15000)
            if (n < 0) throw IOException("USB read failed")
            if (n == 0) continue // zero-length packet terminating a data phase
            var off = 0
            if (remaining == 0L) {
                val b = Ptp.wrap(readBuf)
                val len = b.getInt(0).toLong() and 0xFFFFFFFFL
                val type = b.getShort(4).toInt()
                val code = b.getShort(6).toInt() and 0xFFFF
                when (type) {
                    Ptp.CONTAINER_RESPONSE -> {
                        if (code != Ptp.RESP_OK) throw PtpException(code, "PTP error 0x%04X".format(code))
                        return (out as? ByteArrayOutputStream)?.toByteArray() ?: ByteArray(0)
                    }
                    Ptp.CONTAINER_DATA -> {
                        unknownLen = len == 0xFFFFFFFFL // >4 GB objects (long MOV clips)
                        remaining = if (unknownLen) Long.MAX_VALUE else len - Ptp.HEADER_SIZE
                        off = Ptp.HEADER_SIZE
                    }
                    else -> continue // event / unknown
                }
            }
            val chunk = minOf((n - off).toLong(), remaining).toInt()
            if (chunk > 0) out.write(readBuf, off, chunk)
            if (unknownLen) { if (n < epIn.maxPacketSize) { remaining = 0; unknownLen = false } }
            else remaining -= chunk
        }
    }

    fun deviceInfo() = Ptp.parseDeviceInfo(transact(Ptp.OP_GET_DEVICE_INFO))
    fun objectInfo(h: Int) = Ptp.parseObjectInfo(h, transact(Ptp.OP_GET_OBJECT_INFO, intArrayOf(h)))

    /**
     * Incremental listing: handles are cheap (one call), per-object info is not. Anything in [known]
     * (from the on-disk cache) is reused; only unseen handles are queried, and [onNew] gets them in batches.
     * Falls back to walking folders for bodies (some Sony/Fuji) that don't answer "all objects".
     * Returns every file currently on the camera.
     */
    fun sync(known: Map<Int, Ptp.ObjectInfo>, onNew: (List<Ptp.ObjectInfo>) -> Unit): List<Ptp.ObjectInfo> {
        val storages = runCatching { Ptp.parseHandles(transact(Ptp.OP_GET_STORAGE_IDS)) }.getOrDefault(intArrayOf(-1))
        val all = ArrayList<Ptp.ObjectInfo>()
        val batch = ArrayList<Ptp.ObjectInfo>()
        fun take(h: Int, walk: ((Ptp.ObjectInfo) -> Unit)? = null) {
            val k = known[h]
            if (k != null) { all.add(k); return }
            val i = objectInfo(h)
            if (i.isFolder) { walk?.invoke(i); return }
            all.add(i); batch.add(i)
            if (batch.size >= 40) { onNew(batch.toList()); batch.clear() }
        }
        fun walk(storage: Int, parent: Int, depth: Int) {
            if (depth > 6) return
            for (h in Ptp.parseHandles(transact(Ptp.OP_GET_OBJECT_HANDLES, intArrayOf(storage, 0, parent))))
                take(h) { f -> walk(storage, f.handle, depth + 1) }
        }
        for (st in (if (storages.isEmpty()) intArrayOf(-1) else storages)) {
            val flat = runCatching { Ptp.parseHandles(transact(Ptp.OP_GET_OBJECT_HANDLES, intArrayOf(st, 0, 0))) }
                .getOrDefault(IntArray(0))
            if (flat.isNotEmpty()) flat.forEach { take(it) } else runCatching { walk(st, -1, 0) } // root = 0xFFFFFFFF
        }
        if (batch.isNotEmpty()) onNew(batch.toList())
        return all
    }

    /** Standard PTP DeleteObject. Fails (non-OK response) for protected files or read-only media. */
    fun delete(handle: Int) { transact(Ptp.OP_DELETE_OBJECT, intArrayOf(handle, 0)) }

    fun thumbnail(handle: Int): ByteArray = transact(Ptp.OP_GET_THUMB, intArrayOf(handle))
    fun download(handle: Int, out: OutputStream) { transact(Ptp.OP_GET_OBJECT, intArrayOf(handle), out) }

    override fun close() {
        runCatching { transact(Ptp.OP_CLOSE_SESSION) }
        conn?.releaseInterface(iface); conn?.close(); conn = null
    }
}
