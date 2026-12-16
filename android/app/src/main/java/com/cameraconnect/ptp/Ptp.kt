package com.cameraconnect.ptp

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** PTP (ISO 15740) constants and pure-Kotlin codec helpers (no Android deps → unit-testable). */
object Ptp {
    const val CONTAINER_COMMAND = 1
    const val CONTAINER_DATA = 2
    const val CONTAINER_RESPONSE = 3
    const val CONTAINER_EVENT = 4
    const val HEADER_SIZE = 12

    const val OP_GET_DEVICE_INFO = 0x1001
    const val OP_OPEN_SESSION = 0x1002
    const val OP_CLOSE_SESSION = 0x1003
    const val OP_GET_STORAGE_IDS = 0x1004
    const val OP_GET_OBJECT_HANDLES = 0x1007
    const val OP_GET_OBJECT_INFO = 0x1008
    const val OP_GET_OBJECT = 0x1009
    const val OP_GET_THUMB = 0x100A
    const val OP_DELETE_OBJECT = 0x100B

    const val RESP_OK = 0x2001
    const val FORMAT_ASSOCIATION = 0x3001 // folder

    fun buf(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    fun wrap(b: ByteArray): ByteBuffer = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)

    fun container(type: Int, code: Int, txId: Int, params: IntArray = IntArray(0), payload: ByteArray = ByteArray(0)): ByteArray {
        val b = buf(HEADER_SIZE + params.size * 4 + payload.size)
        b.putInt(b.capacity()); b.putShort(type.toShort()); b.putShort(code.toShort()); b.putInt(txId)
        params.forEach { b.putInt(it) }
        b.put(payload)
        return b.array()
    }

    /** PTP string: u8 char count (incl. NUL), then UTF-16LE. */
    fun ByteBuffer.getPtpString(): String {
        val n = get().toInt() and 0xFF
        if (n == 0) return ""
        val sb = StringBuilder()
        repeat(n) { sb.append(short.toInt().toChar()) }
        return sb.toString().trimEnd('\u0000')
    }

    fun parseHandles(data: ByteArray): IntArray {
        val b = wrap(data)
        val n = b.int
        return IntArray(n) { b.int }
    }

    data class ObjectInfo(
        val handle: Int, val storageId: Int, val format: Int, val size: Long,
        val thumbSize: Long, val width: Int, val height: Int, val parent: Int,
        val filename: String, val captureDate: String,
    ) {
        /** Stable identity across sessions (handles can be renumbered): name + size + capture time. */
        val uid: String by lazy {
            java.security.MessageDigest.getInstance("SHA-1").digest("$filename|$size|$captureDate".toByteArray())
                .joinToString("") { "%02x".format(it) }.take(20)
        }
        val isFolder get() = format == FORMAT_ASSOCIATION
        val ext get() = filename.substringAfterLast('.', "").lowercase()
    }

    fun parseObjectInfo(handle: Int, data: ByteArray): ObjectInfo {
        val b = wrap(data)
        val storage = b.int
        val format = b.short.toInt() and 0xFFFF
        b.short                                  // protection status
        val size = b.int.toLong() and 0xFFFFFFFFL
        b.short                                  // thumb format
        val thumbSize = b.int.toLong() and 0xFFFFFFFFL
        b.int; b.int                             // thumb w/h
        val w = b.int; val h = b.int
        b.int                                    // bit depth
        val parent = b.int
        b.short; b.int; b.int                    // assoc type, desc, sequence
        val name = b.getPtpString()
        val date = b.getPtpString()
        return ObjectInfo(handle, storage, format, size, thumbSize, w, h, parent, name, date)
    }

    data class DeviceInfo(val manufacturer: String, val model: String, val serial: String, val ops: Set<Int> = emptySet())

    fun parseDeviceInfo(data: ByteArray): DeviceInfo = try {
        val b = wrap(data)
        b.short; b.int; b.short; b.getPtpString(); b.short       // version, vendor ext id/ver/desc, functional mode
        val nOps = b.int; val ops = HashSet<Int>().apply { repeat(nOps) { add(b.short.toInt() and 0xFFFF) } }
        repeat(4) { val n = b.int; b.position(b.position() + n * 2) } // events, props, capture fmts, image fmts
        val man = b.getPtpString(); val model = b.getPtpString(); b.getPtpString()
        DeviceInfo(man, model, b.getPtpString(), ops)
    } catch (e: Exception) { DeviceInfo("", "", "") }
}
