package com.canonconnect.ptp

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

    /** Runs one PTP transaction. Data-in payload goes to [sink] if given, else is returned. */
    fun transact(op: Int, params: IntArray = IntArray(0), sink: OutputStream? = null): ByteArray {
        val c = conn ?: throw IOException("Not connected")
        val tx = if (op == Ptp.OP_OPEN_SESSION) 0 else ++txId
        val cmd = Ptp.container(Ptp.CONTAINER_COMMAND, op, tx, params)
        if (c.bulkTransfer(epOut, cmd, cmd.size, 5000) < 0) throw IOException("USB write failed")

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

    /** Lists files, delivering them in batches so the UI fills while a big card is still being read. */
    fun listObjects(onBatch: (List<Ptp.ObjectInfo>) -> Unit) {
        val handles = Ptp.parseHandles(transact(Ptp.OP_GET_OBJECT_HANDLES, intArrayOf(-1, 0, 0)))
        val batch = ArrayList<Ptp.ObjectInfo>()
        for (h in handles) {
            val info = Ptp.parseObjectInfo(h, transact(Ptp.OP_GET_OBJECT_INFO, intArrayOf(h)))
            if (!info.isFolder) batch.add(info)
            if (batch.size >= 40) { onBatch(batch.toList()); batch.clear() }
        }
        if (batch.isNotEmpty()) onBatch(batch.toList())
    }

    fun thumbnail(handle: Int): ByteArray = transact(Ptp.OP_GET_THUMB, intArrayOf(handle))
    fun download(handle: Int, out: OutputStream) { transact(Ptp.OP_GET_OBJECT, intArrayOf(handle), out) }

    override fun close() {
        runCatching { transact(Ptp.OP_CLOSE_SESSION) }
        conn?.releaseInterface(iface); conn?.close(); conn = null
    }
}
