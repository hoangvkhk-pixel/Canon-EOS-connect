package com.cameraconnect.canon

import com.cameraconnect.ptp.Ptp
import com.cameraconnect.ptp.PtpConnection
import com.cameraconnect.ptp.PtpException
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** Canon EOS PTP vendor extension (the protocol EOS Utility speaks). Codes follow libgphoto2's documented set. */
object Eos {
    const val OP_SET_REMOTE_MODE = 0x9114
    const val OP_SET_EVENT_MODE = 0x9115
    const val OP_GET_EVENT = 0x9116
    const val OP_SET_PROP = 0x9110          // SetDevicePropValueEx
    const val OP_REMOTE_RELEASE = 0x910F    // older bodies
    const val OP_RELEASE_ON = 0x9128        // newer bodies (1 = half press, 2 = full press)
    const val OP_RELEASE_OFF = 0x9129
    const val OP_GET_VIEWFINDER = 0x9153     // one live-view frame
    const val OP_DRIVE_LENS = 0x9155         // manual focus step: 1..3 near, 0x8001..0x8003 far
    const val OP_REQUEST_PROP = 0x9127       // ask the camera to re-send one property
    const val OP_SET_STD = 0x1016            // plain PTP SetDevicePropValue (fallback)

    const val P_APERTURE = 0xD101
    const val P_SHUTTER = 0xD102
    const val P_ISO = 0xD103
    const val P_EXPCOMP = 0xD104
    const val P_AEMODE = 0xD105
    const val P_WB = 0xD109
    const val P_COLORTEMP = 0xD10A          // Kelvin, used when WB = "Color temp." (9)
    const val P_DRIVE = 0xD106              // single / continuous / self-timer
    const val P_METERING = 0xD107
    const val P_AE_SET = 0xD138             // writes the exposure mode (P/Tv/Av/M/Bulb/C1…); 0xD105 then reports it. Seen on the 1D X.
    const val P_IMAGE_FORMAT = 0xD120       // image quality: a structure, decoded below from real camera events
    const val P_EVF_OUT = 0xD1B0            // live view output: 0 off, 2 = to the PC/phone
    const val P_EVF_MODE = 0xD1B1           // live view mode: 0 off, 1 on
    const val P_AF = 0xD108                 // One Shot / AI Servo / AI Focus
    const val P_STYLE = 0xD110              // Picture Style selection. (0xD150..0xD158 are the per-style parameter blocks, not the choice.)
    val CONTINUOUS = setOf(1, 4, 5, 7)

    const val EV_PROP_CHANGED = 0xC189
    const val EV_AVAIL_CHANGED = 0xC18A
    const val EV_OBJECT_ADDED = 0xC181
    const val EV_OBJECT_ADDED_EX = 0xC1A7

    private val KNOWN_PROPS = setOf(P_ISO, P_APERTURE, P_SHUTTER, P_EXPCOMP, P_AEMODE, P_WB, P_COLORTEMP, P_DRIVE, P_METERING, P_AF, P_AE_SET, P_EVF_OUT, P_EVF_MODE)
    private fun isStyleCode(v: Int) = v in 0x21..0x2F || v in 0x81..0x8F

    /**
     * Which property carries the Picture Style on this body? Bodies differ, so look for the one whose choices
     * are all style codes; fall back to the documented 0xD150.
     */
    fun detectStyleProp(avail: Map<Int, List<Int>>): Int =
        avail.filter { (k, v) -> k !in KNOWN_PROPS && v.size >= 3 && v.all(::isStyleCode) }
            .maxByOrNull { it.value.size }?.key ?: P_STYLE

    /**
     * One stored-file format. type: 1 JPEG, 6 RAW. size: 0 L, 1 M, 2 S (for RAW: RAW / M-RAW / S-RAW).
     * comp: JPEG 3 = Fine, 2 = Normal; RAW 4. Layout seen from a 7D: [count] then per entry [0x10, type, size, comp] (all u32 LE).
     * Checked against the camera's shots-remaining counter while cycling through the qualities.
     */
    data class Fmt(val type: Int, val size: Int, val comp: Int)

    private fun le(v: Int) = "%02X%02X%02X%02X".format(v and 0xFF, (v ushr 8) and 0xFF, (v ushr 16) and 0xFF, (v ushr 24) and 0xFF)
    private fun word(h: String) = (h.substring(6, 8) + h.substring(4, 6) + h.substring(2, 4) + h.substring(0, 2)).toLong(16).toInt()

    /** The value payload exactly as the camera reports it (hex), for comparing after a set. */
    fun formatRaw(es: List<Fmt>) = le(es.size) + es.joinToString("") { le(0x10) + le(it.type) + le(it.size) + le(it.comp) }

    fun decodeFormat(raw: String): List<Fmt>? {
        if (raw.length < 8 || raw.length % 8 != 0) return null
        val w = raw.chunked(8).map(::word)
        val n = w[0]
        if (n !in 1..3 || w.size < 1 + 4 * n) return null
        return (0 until n).map { i -> Fmt(w[2 + 4 * i], w[3 + 4 * i], w[4 + 4 * i]) }
    }

    fun fmtName(f: Fmt): String = when (f.type) {
        6 -> when (f.size) { 0 -> "RAW"; 1 -> "M-RAW"; 2 -> "S-RAW"; else -> "RAW(${f.size})" }
        1 -> "JPEG " + when (f.size) { 0 -> "L"; 1 -> "M"; 2 -> "S"; 5 -> "M2"; 14 -> "S1"; 15 -> "S2"; 16 -> "S3"; else -> "#${f.size}" } +
             " " + when (f.comp) { 3 -> "Fine"; 2 -> "Normal"; else -> "c${f.comp}" }
        else -> "type ${f.type}"
    }
    fun formatName(es: List<Fmt>) = es.joinToString(" + ") { fmtName(it) }

    val FORMAT_PRESETS: List<List<Fmt>> = listOf(
        listOf(Fmt(1, 0, 3)), listOf(Fmt(1, 0, 2)), listOf(Fmt(1, 1, 3)), listOf(Fmt(1, 1, 2)), listOf(Fmt(1, 2, 3)), listOf(Fmt(1, 2, 2)),
        listOf(Fmt(6, 0, 4)), listOf(Fmt(6, 1, 4)), listOf(Fmt(6, 2, 4)),
        listOf(Fmt(6, 0, 4), Fmt(1, 0, 3)), listOf(Fmt(6, 0, 4), Fmt(1, 0, 2)))

    fun supported(ops: Set<Int>) = OP_SET_REMOTE_MODE in ops && OP_GET_EVENT in ops && OP_SET_PROP in ops

    val STYLES = linkedMapOf(0x81 to "Standard", 0x82 to "Portrait", 0x83 to "Landscape", 0x84 to "Neutral",
        0x85 to "Faithful", 0x86 to "Monochrome", 0x87 to "Auto", 0x21 to "User Def. 1", 0x22 to "User Def. 2", 0x23 to "User Def. 3")
    val WB = mapOf(0 to "Auto", 1 to "Daylight", 2 to "Cloudy", 3 to "Tungsten", 4 to "Fluorescent", 5 to "Flash",
        6 to "Custom", 8 to "Shade", 9 to "Color temp.", 10 to "PC-1", 11 to "PC-2", 12 to "PC-3", 15 to "Custom 2")
    val DRIVE = mapOf(0 to "Single", 1 to "Continuous", 2 to "Video", 4 to "High-speed continuous", 5 to "Low-speed continuous",
        6 to "Silent single", 7 to "Self-timer 10 s + continuous", 0x10 to "Self-timer 10 s", 0x11 to "Self-timer 2 s")
    val AF = mapOf(0 to "One Shot", 1 to "AI Servo", 2 to "AI Focus", 3 to "Manual")
    val METERING = mapOf(1 to "Spot", 3 to "Evaluative", 4 to "Partial", 5 to "Center-weighted")
    val AE = mapOf(0 to "P", 1 to "Tv", 2 to "Av", 3 to "M", 4 to "Bulb", 5 to "A-DEP", 6 to "DEP", 7 to "C1", 8 to "C2", 9 to "C3")

    private val ISO_STD = listOf(100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000,
        6400, 8000, 10000, 12800, 16000, 20000, 25600, 32000, 40000, 51200, 64000, 80000, 102400)
    private val AV_STD = listOf(1.0, 1.1, 1.2, 1.4, 1.6, 1.8, 2.0, 2.2, 2.5, 2.8, 3.2, 3.5, 4.0, 4.5, 5.0, 5.6, 6.3, 7.1, 8.0, 9.0,
        10.0, 11.0, 13.0, 14.0, 16.0, 18.0, 20.0, 22.0, 25.0, 29.0, 32.0, 36.0, 40.0, 45.0, 51.0, 57.0, 64.0)
    private val TV_LONG = listOf(30.0, 25.0, 20.0, 15.0, 13.0, 10.0, 8.0, 6.0, 5.0, 4.0, 3.2, 2.5, 2.0, 1.6, 1.3, 1.0)
    private val TV_FAST = listOf(2, 3, 4, 5, 6, 8, 10, 13, 15, 20, 25, 30, 40, 50, 60, 80, 100, 125, 160, 200, 250, 320, 400, 500,
        640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000)

    private fun <T : Number> nearest(x: Double, list: List<T>) = list.minByOrNull { abs(it.toDouble() - x) }!!

    /** Human label for a camera property value. Unknown codes show as hex rather than a wrong guess. */
    fun label(prop: Int, v: Int): String = when (prop) {
        P_ISO -> if (v == 0) "Auto" else nearest(100 * 2.0.pow((v - 0x48) / 8.0), ISO_STD).toString()
        P_APERTURE -> "f/" + nearest(2.0.pow((v - 8) / 16.0), AV_STD).let { if (it < 10) "%.1f".format(it) else it.toInt().toString() }
        P_SHUTTER -> when {
            v == 0x04 || v == 0x0C -> "Bulb"
            else -> { val t = 2.0.pow((0x38 - v) / 8.0)
                if (t >= 1) nearest(t, TV_LONG).let { if (it % 1.0 == 0.0) "${it.toInt()}\"" else "$it\"" }
                else "1/" + nearest(1 / t, TV_FAST) }
        }
        P_EXPCOMP -> "%+.1f EV".format(v.toByte() / 8.0)
        P_WB -> WB[v] ?: "0x%X".format(v)
        P_STYLE -> STYLES[v] ?: "0x%X".format(v)
        P_COLORTEMP -> "$v K"
        P_DRIVE -> DRIVE[v] ?: "0x%X".format(v)
        P_AF -> AF[v] ?: "0x%X".format(v)
        P_AE_SET -> AE[v] ?: "0x%X".format(v)
        P_METERING -> METERING[v] ?: "0x%X".format(v)
        P_AEMODE -> AE[v] ?: "0x%X".format(v)
        else -> STYLES[v] ?: "0x%X".format(v)
    }

    /** Menu order for a property's choices: smallest to largest as the camera shows them. */
    fun sorted(prop: Int, values: List<Int>): List<Int> = when (prop) {
        P_EXPCOMP -> values.distinct().sortedBy { it.toByte().toInt() }   // signed eighths of a stop
        P_STYLE -> values.distinct()
        else -> values.distinct().sortedBy { it.toLong() and 0xFFFFFFFFL }
    }

    sealed class Event {
        /** [raw] = the whole value payload as hex (capped); some properties are long structures, not one number. */
        data class Prop(val code: Int, val value: Int, val raw: String = "") : Event()
        data class Avail(val code: Int, val values: List<Int>) : Event()
        data class Added(val handle: Int) : Event()
        data class Other(val type: Int, val hex: String) : Event()
    }

    /** GetEvent payload = records of [u32 size][u32 type][payload]; size 8 / type 0 ends the list. */
    fun parseEvents(data: ByteArray): List<Event> {
        val b = Ptp.wrap(data); val out = ArrayList<Event>(); var pos = 0
        while (pos + 8 <= data.size) {
            val size = b.getInt(pos); val type = b.getInt(pos + 4)
            if (size < 8 || type == 0 || pos + size > data.size) break
            val p = pos + 8
            when (type) {
                EV_PROP_CHANGED -> if (size >= 16) out += Event.Prop(b.getInt(p), b.getInt(p + 4),
                    (0 until minOf(size - 12, 64)).joinToString("") { "%02X".format(data[p + 4 + it]) })
                EV_AVAIL_CHANGED -> if (size >= 20) {
                    val code = b.getInt(p); val dt = b.getInt(p + 4); val n = b.getInt(p + 8)
                    // Entry width: trust the record's own size first (the datatype code is not a reliable width).
                    val bytes = size - 8 - 12
                    val w = if (n > 0 && bytes % n == 0 && bytes / n in 1..4 && bytes / n != 3) bytes / n
                            else when (dt) { 1, 2 -> 1; 3, 4 -> 2; else -> 4 }
                    if (n in 0..512 && p + 12 + n * w <= pos + size) out += Event.Avail(code, (0 until n).map { i ->
                        val o = p + 12 + i * w
                        when (w) { 1 -> b.get(o).toInt() and 0xFF; 2 -> b.getShort(o).toInt() and 0xFFFF; else -> b.getInt(o) }
                    })
                }
                EV_OBJECT_ADDED, EV_OBJECT_ADDED_EX -> if (size >= 12) out += Event.Added(b.getInt(p))
                else -> out += Event.Other(type, (0 until minOf(size - 8, 24)).joinToString("") { "%02X".format(data[p + it]) })
            }
            pos += size
        }
        return out
    }
}

/** Remote-control session on top of an open PTP connection. Call only while holding the USB lock. */
class CanonRemote(private val c: PtpConnection, private val ops: Set<Int>) {
    fun enter() {
        c.transact(Eos.OP_SET_REMOTE_MODE, intArrayOf(1))
        c.transact(Eos.OP_SET_EVENT_MODE, intArrayOf(1))
    }

    fun exit() {
        runCatching { c.transact(Eos.OP_SET_EVENT_MODE, intArrayOf(0)) }
        runCatching { c.transact(Eos.OP_SET_REMOTE_MODE, intArrayOf(0)) }
    }

    /** Must be polled regularly while in remote mode, or the camera's event queue backs up. */
    fun poll(): List<Eos.Event> = Eos.parseEvents(c.transact(Eos.OP_GET_EVENT))

    fun set(prop: Int, value: Int) {
        val d = Ptp.buf(12).apply { putInt(12); putInt(prop); putInt(value) }.array()
        c.transact(Eos.OP_SET_PROP, dataOut = d)
    }

    /** [holdMs] keeps the shutter pressed that long, so continuous drive modes fire a burst. */
    fun setImageFormat(es: List<Eos.Fmt>) {
        val total = 12 + 16 * es.size
        val b = Ptp.buf(total).apply { putInt(total); putInt(Eos.P_IMAGE_FORMAT); putInt(es.size) }
        es.forEach { b.putInt(0x10); b.putInt(it.type); b.putInt(it.size); b.putInt(it.comp) }
        c.transact(Eos.OP_SET_PROP, dataOut = b.array())
    }

    fun liveStart() { set(Eos.P_EVF_MODE, 1); set(Eos.P_EVF_OUT, 2) }
    fun liveStop() { runCatching { set(Eos.P_EVF_OUT, 0) }; runCatching { set(Eos.P_EVF_MODE, 0) } }
    fun liveFrame(): ByteArray = c.transact(Eos.OP_GET_VIEWFINDER, intArrayOf(0x00100000))
    fun driveLens(code: Int) { c.transact(Eos.OP_DRIVE_LENS, intArrayOf(code)) }

    /** Asks the camera to report a property's current value again (comes back as an event). */
    fun readBack(prop: Int) { c.transact(Eos.OP_REQUEST_PROP, intArrayOf(prop)) }

    /** Fallback when the Canon-specific set is acknowledged but nothing changes. */
    fun setStandard(prop: Int, value: Int) {
        c.transact(Eos.OP_SET_STD, intArrayOf(prop), dataOut = Ptp.buf(4).apply { putInt(value) }.array())
    }

    fun shoot(holdMs: Long = 0) {
        if (Eos.OP_RELEASE_ON in ops) {
            runCatching { c.transact(Eos.OP_RELEASE_ON, intArrayOf(1)) }   // half press / AF; may fail on manual focus
            try { c.transact(Eos.OP_RELEASE_ON, intArrayOf(2)); if (holdMs > 0) Thread.sleep(holdMs) }  // full press
            finally {
                runCatching { c.transact(Eos.OP_RELEASE_OFF, intArrayOf(2)) }
                runCatching { c.transact(Eos.OP_RELEASE_OFF, intArrayOf(1)) }
            }
        } else {
            repeat(3) { try { c.transact(Eos.OP_REMOTE_RELEASE); return }
                catch (e: PtpException) { if (e.code != 0x2019 || it == 2) throw e; Thread.sleep(300) } } // 0x2019 = device busy
        }
    }
}
