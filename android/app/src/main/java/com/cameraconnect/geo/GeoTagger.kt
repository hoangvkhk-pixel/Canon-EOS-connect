package com.cameraconnect.geo

import android.content.ContentValues
import android.content.Context
import android.location.Location
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.cameraconnect.R
import com.cameraconnect.t
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

data class TrackPoint(val t: Long, val lat: Double, val lon: Double, val ele: Double?) {
    fun toLocation() = Location("gpx").apply {
        latitude = lat; longitude = lon; time = t * 1000
        ele?.let { altitude = it }
    }
}

object GpxParser {
    /** Reads <trkpt lat lon><ele/><time/></trkpt> — the format GPSLogger writes by default. */
    fun parse(input: InputStream): List<TrackPoint> {
        val p = XmlPullParserFactory.newInstance().newPullParser().apply { setInput(input, null) }
        val out = ArrayList<TrackPoint>()
        var lat = 0.0; var lon = 0.0; var ele: Double? = null; var time: Long? = null; var inPt = false; var tag = ""
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> {
                    tag = p.name
                    if (tag == "trkpt") {
                        inPt = true; ele = null; time = null
                        lat = p.getAttributeValue(null, "lat")?.toDoubleOrNull() ?: 0.0
                        lon = p.getAttributeValue(null, "lon")?.toDoubleOrNull() ?: 0.0
                    }
                }
                XmlPullParser.TEXT -> if (inPt) when (tag) {
                    "ele" -> ele = p.text.trim().toDoubleOrNull()
                    "time" -> time = runCatching { Instant.parse(p.text.trim()).epochSecond }.getOrNull()
                }
                XmlPullParser.END_TAG -> {
                    if (p.name == "trkpt") { inPt = false; time?.let { out.add(TrackPoint(it, lat, lon, ele)) } }
                    tag = ""
                }
            }
        }
        return out
    }
}

class GeoTagger(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("geo", Context.MODE_PRIVATE)
    @Volatile private var points: List<TrackPoint> = emptyList()

    var enabled: Boolean get() = prefs.getBoolean("on", false); set(v) { prefs.edit().putBoolean("on", v).apply() }
    /** UTC offset of the camera's clock, minutes (camera is normally set to local time). */
    var tzMinutes: Int
        get() = prefs.getInt("tz", TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000)
        set(v) { prefs.edit().putInt("tz", v).apply() }
    /** Seconds to ADD to the camera clock to get true time (camera running slow → positive). */
    var shiftSec: Int get() = prefs.getInt("shift", 0); set(v) { prefs.edit().putInt("shift", v).apply() }
    val sources: Set<String> get() = prefs.getStringSet("src", emptySet()) ?: emptySet()

    fun addSource(uri: Uri) {
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        prefs.edit().putStringSet("src", sources + uri.toString()).apply()
    }
    fun clearSources() { prefs.edit().remove("src").apply(); points = emptyList() }

    /** (Re)reads every GPX file; returns a one-line summary. Call off the main thread. */
    fun reload(): String {
        val all = ArrayList<TrackPoint>()
        for (s in sources) runCatching {
            val uri = Uri.parse(s)
            if (DocumentsContract.isTreeUri(uri)) gpxFilesIn(uri).forEach { all += read(it) } else all += read(uri)
        }
        points = all.sortedBy { it.t }
        if (points.isEmpty()) return ctx.t(if (sources.isEmpty()) R.string.geo_none else R.string.geo_none_read)
        val f = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).apply { timeZone = TimeZone.getTimeZone(ZoneOffset.ofTotalSeconds(tzMinutes * 60)) }
        return ctx.t(R.string.geo_summary, points.size, f.format(Date(points.first().t * 1000)), f.format(Date(points.last().t * 1000)))
    }

    private fun read(uri: Uri) = ctx.contentResolver.openInputStream(uri)?.use { GpxParser.parse(it) } ?: emptyList()

    private fun gpxFilesIn(tree: Uri): List<Uri> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val out = ArrayList<Uri>()
        ctx.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getString(1).endsWith(".gpx", true)) out += DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
        }
        return out
    }

    /** Position at the moment the photo was taken (PTP date "YYYYMMDDThhmmss", camera-local), or null. */
    fun locate(captureDate: String): TrackPoint? {
        val pts = points
        if (pts.isEmpty() || captureDate.length < 15) return null
        val local = runCatching { LocalDateTime.parse(captureDate.take(15), DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")) }.getOrNull() ?: return null
        val t = local.toEpochSecond(ZoneOffset.ofTotalSeconds(tzMinutes * 60)) + shiftSec
        var lo = 0; var hi = pts.size                       // first index with pts[i].t >= t
        while (lo < hi) { val m = (lo + hi) ushr 1; if (pts[m].t < t) lo = m + 1 else hi = m }
        val after = pts.getOrNull(lo); val before = pts.getOrNull(lo - 1)
        if (before != null && after != null && after.t - before.t <= 600) {   // bracketed by two close fixes → interpolate
            val f = if (after.t == before.t) 0.0 else (t - before.t).toDouble() / (after.t - before.t)
            return TrackPoint(t, before.lat + (after.lat - before.lat) * f, before.lon + (after.lon - before.lon) * f,
                if (before.ele != null && after.ele != null) before.ele + (after.ele - before.ele) * f else before.ele)
        }
        val near = listOfNotNull(before, after).minByOrNull { abs(it.t - t) } ?: return null
        return if (abs(near.t - t) <= 300) near else null                     // otherwise: no fix close enough
    }

    /** RAW/other files can't get EXIF written safely: save a .xmp sidecar in Documents/Camera Connect. */
    fun writeXmpSidecar(filename: String, p: TrackPoint) {
        fun dm(v: Double, pos: Char, neg: Char): String {
            val a = abs(v); val d = a.toInt(); val m = (a - d) * 60
            return "%d,%.5f%c".format(Locale.US, d, m, if (v >= 0) pos else neg)
        }
        val alt = p.ele?.let { """ exif:GPSAltitude="${(abs(it) * 100).toLong()}/100" exif:GPSAltitudeRef="${if (it < 0) 1 else 0}"""" } ?: ""
        val xmp = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
<rdf:Description rdf:about="" xmlns:exif="http://ns.adobe.com/exif/1.0/" exif:GPSVersionID="2.2.0.0" exif:GPSLatitude="${dm(p.lat, 'N', 'S')}" exif:GPSLongitude="${dm(p.lon, 'E', 'W')}"$alt/>
</rdf:RDF></x:xmpmeta>"""
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename.substringBeforeLast('.') + ".xmp")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/rdf+xml")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Documents/Camera Connect")
        }
        val cr = ctx.contentResolver
        val uri = cr.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v) ?: error("sidecar insert failed")
        cr.openOutputStream(uri)!!.use { it.write(xmp.toByteArray()) }
    }
}
