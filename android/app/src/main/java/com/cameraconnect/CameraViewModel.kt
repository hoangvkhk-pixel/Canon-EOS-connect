package com.cameraconnect

import android.app.Application
import android.app.PendingIntent
import android.content.*
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.cameraconnect.canon.CanonRemote
import com.cameraconnect.canon.Eos
import com.cameraconnect.geo.GeoTagger
import com.cameraconnect.ptp.Ptp
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import com.cameraconnect.ptp.PtpConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.OutputStream

enum class Filter(@androidx.annotation.StringRes val label: Int) {
    ALL(R.string.filter_all), PHOTO(R.string.filter_photo), RAW(R.string.filter_raw), VIDEO(R.string.filter_video)
}

private val RAW_EXT = setOf("cr2", "cr3", "crw", "nef", "nrw", "arw", "sr2", "srf", "raf", "rw2", "orf", "dng")
private val VIDEO_EXT = setOf("mov", "mp4", "mxf", "avi", "mts", "m2ts", "mpg")
fun Ptp.ObjectInfo.matches(f: Filter) = when (f) {
    Filter.ALL -> true
    Filter.RAW -> ext in RAW_EXT
    Filter.VIDEO -> ext in VIDEO_EXT
    Filter.PHOTO -> ext !in RAW_EXT && ext !in VIDEO_EXT
}

class CameraViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    private val usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
    private val lock = Mutex() // PTP = one transaction at a time; held per file so thumbnails interleave
    private var conn: PtpConnection? = null
    private var device: UsbDevice? = null
    private var job: Job? = null

    var status by mutableStateOf(ctx.t(R.string.status_plug))
        private set
    var objects by mutableStateOf<List<Ptp.ObjectInfo>>(emptyList()); private set
    var filter by mutableStateOf(Filter.ALL)
    var onlyNew by mutableStateOf(false)
    var downloaded by mutableStateOf<Set<String>>(emptySet()); private set
    private var cache: CameraCache? = null

    // ---- deleting ----
    var deleting by mutableStateOf(false); private set
    val canDeleteOnCamera get() = Ptp.OP_DELETE_OBJECT in deviceOps
    val selectedNotDownloaded get() = objects.count { it.handle in selected && it.uid !in downloaded }

    /** Deletes the selected files from the camera card and/or from the copies this app saved on the phone. */
    fun deleteSelected(fromCamera: Boolean, fromPhone: Boolean) {
        val items = objects.filter { it.handle in selected }
        if (items.isEmpty() || deleting || downloading || (!fromCamera && !fromPhone)) return
        deleting = true
        viewModelScope.launch(Dispatchers.IO) {
            var cam = 0; var ph = 0; var failed = 0
            val removed = HashSet<Int>()
            try {
                for ((i, o) in items.withIndex()) {
                    status = ctx.t(R.string.del_running, i + 1, items.size, o.filename)
                    if (fromPhone && deleteFromPhone(o)) { ph++; downloaded = downloaded - o.uid; runCatching { cache?.unmarkDownloaded(o.uid) } }
                    if (fromCamera) {
                        try { lock.withLock { conn!!.delete(o.handle) }; cam++; removed.add(o.handle) }
                        catch (e: Exception) { failed++ }
                    }
                }
            } finally {
                if (removed.isNotEmpty()) {
                    objects = objects.filter { it.handle !in removed }
                    removed.forEach { thumbs.remove(it); previews.remove(it) }
                    runCatching { cache?.saveIndex(objects) }
                }
                selected.removeAll(removed)
                status = ctx.t(R.string.del_done, cam, ph) + if (failed > 0) " · " + ctx.t(R.string.del_failed, failed) else ""
                deleting = false
            }
        }
    }

    private fun deleteFromPhone(o: Ptp.ObjectInfo): Boolean = try {
        val cr = ctx.contentResolver
        val video = o.ext in VIDEO_EXT
        val coll = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                   else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val where = "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?"
        val n = cr.delete(coll, where, arrayOf(o.filename, (if (video) "Movies" else "Pictures") + "/Camera Connect/"))
        runCatching { // geotag sidecar, if one was written for a RAW
            cr.delete(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), where,
                arrayOf(o.filename.substringBeforeLast('.') + ".xmp", "Documents/Camera Connect/"))
        }
        n > 0
    } catch (e: Exception) { false } // e.g. file owned by an earlier install: Android refuses silently-deleting it

    // ---- full-size viewer ----
    var viewerHandle by mutableStateOf<Int?>(null); private set
    val previews = mutableStateMapOf<Int, Bitmap>()
    val previewFailed = mutableStateListOf<Int>()
    var previewLoading by mutableStateOf(false); private set
    private var wantedPreview = -1
    fun openViewer(h: Int) { viewerHandle = h }
    fun closeViewer() { viewerHandle = null; wantedPreview = -1 }

    /** Fetches a large preview for the page the user settled on; skipped if they've already swiped away. */
    fun loadPreview(o: Ptp.ObjectInfo) {
        wantedPreview = o.handle
        if (previews.containsKey(o.handle) || o.handle in previewFailed) return
        viewModelScope.launch(Dispatchers.IO) {
            cache?.readPreview(o)?.let { putPreview(o.handle, it); return@launch }
            if (o.ext in VIDEO_EXT || o.size > (60L shl 20)) { previewFailed.add(o.handle); return@launch }
            lock.withLock {
                if (wantedPreview != o.handle || viewerHandle == null) return@withLock
                previewLoading = true
                try {
                    val buf = java.io.ByteArrayOutputStream(o.size.toInt().coerceIn(65536, 60 shl 20))
                    conn!!.download(o.handle, buf)
                    val bmp = Preview.decode(buf.toByteArray(), o.ext)
                    if (bmp != null) { putPreview(o.handle, bmp); runCatching { cache?.writePreview(o, bmp) } } else previewFailed.add(o.handle)
                } catch (e: Exception) { previewFailed.add(o.handle) } finally { previewLoading = false }
            }
        }
    }

    // ---- live view + manual focus ----
    var liveOn by mutableStateOf(false); private set
    var liveFrame by mutableStateOf<Bitmap?>(null); private set
    private var liveJob: Job? = null

    fun toggleLive() { if (liveOn) liveJob?.cancel() else startLive() }

    private fun startLive() {
        val r = eos ?: return
        liveOn = true; liveFrame = null
        liveJob = viewModelScope.launch(Dispatchers.IO) {
            var fails = 0; var frames = 0
            try {
                lock.withLock { r.liveStart() }
                log("live view requested")
                while (isActive) {
                    try {
                        val d = lock.withLock { r.liveFrame() }
                        val bmp = Preview.largestJpeg(d, 1280)
                        if (bmp != null) { liveFrame = bmp; fails = 0; if (++frames == 1) log("live view: first frame %dx%d".format(bmp.width, bmp.height)) }
                        else if (++fails > 80) throw java.io.IOException("no live view image")
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { if (++fails > 60) throw e; delay(150) }   // the first frames may fail while the mirror flips up
                    delay(60)   // ~15 fps at most: asking faster overloads a USB 2.0 body
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { log("live view stopped: ${e.message}"); remoteStatus = ctx.t(R.string.remote_error, e.message ?: "live view") }
            finally { withContext(NonCancellable) { runCatching { lock.withLock { r.liveStop() } }; liveOn = false; liveFrame = null } }
        }
    }

    fun focusStep(code: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            try { lock.withLock { eos?.driveLens(code) }; log("lens drive 0x%X : OK".format(code)) }
            catch (e: Exception) { log("lens drive 0x%X failed: %s".format(code, e.message)); remoteStatus = ctx.t(R.string.remote_error, e.message ?: "") }
        }
    }

    // ---- Canon remote control ----
    var canRemote by mutableStateOf(false); private set
    var remoteOpen by mutableStateOf(false); private set
    var remoteStatus by mutableStateOf(""); private set
    var shooting by mutableStateOf(false); private set
    var burstSeconds by mutableFloatStateOf(1f)
    val remoteLog = mutableStateListOf<String>()
    private var lastSet: Pair<Int, Int>? = null
    private val otherSeen = HashMap<Pair<Int, String>, Int>()
    private val rawSeen = HashMap<Int, String>()
    fun clearLog() { remoteLog.clear() }
    /** Lets the user mark in the diagnostics log what they are about to do on the camera body. */
    fun logNote(t: String) { if (t.isNotBlank()) log(">>> " + t.trim()) }
    private fun log(s: String) { remoteLog.add(s); while (remoteLog.size > 60) remoteLog.removeAt(0) }
    val lockedProps = mutableStateListOf<Int>()      // properties this body refused to change from the app
    val eosRaw = mutableStateMapOf<Int, String>()    // full value payload (hex) per property
    val eosProps = mutableStateMapOf<Int, Int>()
    val eosAvail = mutableStateMapOf<Int, List<Int>>()
    private var eos: CanonRemote? = null
    private var pollJob: Job? = null
    private var deviceOps: Set<Int> = emptySet()
    private var refreshing = false

    // ---- geotagging from GPSLogger GPX files ----
    private val geo = GeoTagger(app)
    var geoOn by mutableStateOf(geo.enabled); private set
    var geoTz by mutableIntStateOf(geo.tzMinutes); private set
    var geoShift by mutableIntStateOf(geo.shiftSec); private set
    var geoInfo by mutableStateOf(ctx.t(R.string.geo_none)); private set
    fun enableGeo(v: Boolean) { geo.enabled = v; geoOn = v }
    fun setGeoClock(tzMin: Int, shift: Int) { geo.tzMinutes = tzMin; geo.shiftSec = shift; geoTz = tzMin; geoShift = shift; reloadGeo() }
    fun addGeoSource(uri: Uri) { geo.addSource(uri); reloadGeo() }
    fun clearGeo() { geo.clearSources(); geoInfo = geo.reload() }
    fun reloadGeo() { viewModelScope.launch(Dispatchers.IO) { geoInfo = geo.reload() } }
    val thumbs = mutableStateMapOf<Int, Bitmap>()
    val selected = mutableStateListOf<Int>()
    var loading by mutableStateOf(false); private set
    var downloading by mutableStateOf(false); private set
    var progress by mutableFloatStateOf(0f); private set   // 0..1 across the whole batch
    private var anchor: Int? = null

    val visible get() = objects.filter { it.matches(filter) && (!onlyNew || it.uid !in downloaded) }
    val newCount get() = objects.count { it.uid !in downloaded }
    val selectedBytes get() = objects.filter { it.handle in selected }.sumOf { it.size }

    private val permAction = "com.cameraconnect.USB_PERMISSION"
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val dev: UsbDevice? = if (Build.VERSION.SDK_INT >= 33)
                i.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            when (i.action) {
                permAction -> if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && dev != null) connect(dev)
                              else status = ctx.t(R.string.status_perm_denied)
                UsbManager.ACTION_USB_DEVICE_DETACHED -> disconnect()
            }
        }
    }

    init {
        val f = IntentFilter(permAction).apply { addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED) else ctx.registerReceiver(receiver, f)
        reloadGeo()
        scan()
    }

    fun scan() {
        if (conn != null || loading) return
        val dev = usb.deviceList.values.firstOrNull { d ->
            (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE }
        } ?: return
        if (usb.hasPermission(dev)) { connect(dev); return }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        usb.requestPermission(dev, PendingIntent.getBroadcast(ctx, 0, Intent(permAction).setPackage(ctx.packageName), flags))
    }

    private fun connect(dev: UsbDevice) {
        device = dev
        viewModelScope.launch(Dispatchers.IO) {
            lock.withLock {
                loading = true; status = ctx.t(R.string.status_connecting, dev.productName ?: "camera")
                try {
                    conn?.runCatching { abort() }
                    val c = PtpConnection(usb, dev).also { it.open() }
                    conn = c
                    c.logger = { log(it) }
                    val info = c.deviceInfo()
                    deviceOps = info.ops
                    canRemote = Brand.of(dev) == Brand.CANON && Eos.supported(info.ops)
                    val cc = CameraCache(ctx, "${dev.vendorId}-${info.serial.ifBlank { info.model.ifBlank { dev.productId.toString() } }}")
                    cache = cc
                    downloaded = cc.loadDownloaded()

                    // 1) show last session's list immediately, if it still matches the card
                    var known = cc.loadIndex().associateBy { it.handle }
                    if (known.isNotEmpty()) {
                        val probe = known.values.sortedByDescending { it.handle }.take(3)
                        val valid = runCatching {
                            probe.all { p -> c.objectInfo(p.handle).let { it.filename == p.filename && it.size == p.size } }
                        }.getOrDefault(false)
                        if (valid) { objects = known.values.sortedByDescending { it.captureDate }; status = ctx.t(R.string.status_cache_loaded, known.size) }
                        else known = emptyMap() // card was swapped/formatted: handles no longer mean the same files
                    }
                    if (known.isEmpty()) objects = emptyList()

                    // 2) ask the camera only about what the cache doesn't know
                    val all = c.sync(known) { batch ->
                        objects = (objects + batch).sortedByDescending { it.captureDate }
                        status = ctx.t(R.string.status_reading_new, objects.size)
                    }
                    objects = all.sortedByDescending { it.captureDate }
                    cc.saveIndex(all)
                    status = ctx.t(R.string.status_summary, "${Brand.of(dev).label} ${dev.productName ?: ""}".trim(), all.size, newCount)
                } catch (e: Exception) { status = ctx.t(R.string.status_error, e.message ?: "") }
                finally { loading = false }
            }
        }
    }

    fun disconnect() {
        job?.cancel(); closeRemote(); canRemote = false
        runCatching { conn?.abort() }; conn = null; device = null
        objects = emptyList(); thumbs.clear(); synchronized(thumbOrder) { thumbOrder.clear() }; previews.clear(); synchronized(previewOrder) { previewOrder.clear() }; selected.clear(); cache = null
        status = ctx.t(R.string.status_disconnected)
    }

    fun loadThumb(o: Ptp.ObjectInfo) {
        if (thumbs.containsKey(o.handle) || o.thumbSize == 0L) return
        viewModelScope.launch(Dispatchers.IO) {
            cache?.readThumb(o)?.let { putThumb(o.handle, it); return@launch } // no USB needed
            lock.withLock {
                if (thumbs.containsKey(o.handle)) return@withLock
                val bytes = runCatching { conn?.thumbnail(o.handle) }.getOrNull() ?: return@withLock
                runCatching { cache?.writeThumb(o, bytes) }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { putThumb(o.handle, it) }
            }
        }
    }

    // ---- selection ----
    // Bounded in-memory caches: thousands of thumbnails and full-size previews would exhaust the app heap.
    private val thumbOrder = ArrayDeque<Int>()
    private val previewOrder = ArrayDeque<Int>()
    private fun putThumb(h: Int, b: Bitmap) {
        synchronized(thumbOrder) {
            if (thumbs.put(h, b) == null) thumbOrder.addLast(h)
            while (thumbOrder.size > 300) thumbs.remove(thumbOrder.removeFirst())
        }
    }
    private fun putPreview(h: Int, b: Bitmap) {
        synchronized(previewOrder) {
            if (previews.put(h, b) == null) previewOrder.addLast(h)
            while (previewOrder.size > 4) previews.remove(previewOrder.removeFirst())
        }
    }

    fun toggle(h: Int) { if (!selected.remove(h)) selected.add(h); anchor = h }
    /** Long-press: select everything between the last tapped item and this one. */
    fun selectRange(h: Int) {
        val v = visible.map { it.handle }
        val a = v.indexOf(anchor ?: h); val b = v.indexOf(h)
        if (a < 0 || b < 0) return
        v.subList(minOf(a, b), maxOf(a, b) + 1).forEach { if (it !in selected) selected.add(it) }
        anchor = h
    }
    fun selectNew() { visible.forEach { if (it.uid !in downloaded && it.handle !in selected) selected.add(it.handle) } }
    fun selectVisible() { visible.forEach { if (it.handle !in selected) selected.add(it.handle) } }
    fun clearSelection() { selected.clear(); anchor = null }

    // ---- download queue ----
    fun cancelDownload() { job?.cancel() }

    fun downloadSelected() {
        val items = objects.filter { it.handle in selected }
        if (items.isEmpty() || downloading) return
        downloading = true; progress = 0f
        val total = items.sumOf { it.size }.coerceAtLeast(1)
        job = viewModelScope.launch(Dispatchers.IO) {
            val me = coroutineContext.job
            ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java).putExtra("max", items.size))
            var ok = 0; var tagged = 0; var doneBytes = 0L
            val t0 = SystemClock.elapsedRealtime()
            try {
                for ((idx, o) in items.withIndex()) {
                    me.ensureActive()
                    try {
                        lock.withLock {
                            if (save(o) { n ->
                                me.ensureActive()
                                doneBytes += n
                                progress = (doneBytes.toFloat() / total).coerceAtMost(1f)
                                val mbs = doneBytes / 1048576.0 / ((SystemClock.elapsedRealtime() - t0) / 1000.0).coerceAtLeast(0.5)
                                status = ctx.t(R.string.status_downloading, idx + 1, items.size, o.filename, "%.1f".format(mbs))
                            }) tagged++
                        }
                        ok++; selected.remove(o.handle); downloaded = downloaded + o.uid; cache?.markDownloaded(o.uid)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { status = ctx.t(R.string.status_file_error, o.filename, e.message ?: "") }
                    ctx.startService(Intent(ctx, DownloadService::class.java)
                        .putExtra("max", items.size).putExtra("cur", idx + 1).putExtra("text", ctx.t(R.string.notif_progress, idx + 1, items.size)))
                }
                status = ctx.t(R.string.status_saved, ok, items.size) + if (geoOn) ctx.t(R.string.status_geo_tagged, tagged) else ""
            } catch (e: CancellationException) {
                status = ctx.t(R.string.status_cancelled)
                // A half-finished PTP data phase can't be resumed: drop the link and reopen the session.
                runCatching { conn?.abort() }; conn = null
                device?.let { d -> withContext(NonCancellable) { reopen(d) } }
            } finally {
                downloading = false
                ctx.stopService(Intent(ctx, DownloadService::class.java))
            }
        }
    }

    private fun reopen(dev: UsbDevice) {
        try { conn = PtpConnection(usb, dev).also { it.open() }; status = ctx.t(R.string.status_cancel_ready) }
        catch (e: Exception) { status = ctx.t(R.string.status_replug, e.message ?: "") }
    }

    /** Returns true if a GPS position was attached. */
    private fun save(o: Ptp.ObjectInfo, onBytes: (Int) -> Unit): Boolean {
        val video = o.ext in VIDEO_EXT
        val mime = when (o.ext) {
            "jpg", "jpeg" -> "image/jpeg"; "heic", "hif" -> "image/heic"
            "cr2" -> "image/x-canon-cr2"; "cr3" -> "image/x-canon-cr3"; "crw" -> "image/x-canon-crw"
            "nef", "nrw" -> "image/x-nikon-nef"; "arw", "sr2", "srf" -> "image/x-sony-arw"
            "raf" -> "image/x-fuji-raf"; "rw2" -> "image/x-panasonic-rw2"; "orf" -> "image/x-olympus-orf"; "dng" -> "image/x-adobe-dng"
            "mp4" -> "video/mp4"; "mov" -> "video/quicktime"; "avi" -> "video/x-msvideo"; "mts", "m2ts" -> "video/mp2t"
            else -> "application/octet-stream"
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, o.filename)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, (if (video) "Movies" else "Pictures") + "/Camera Connect")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val cr = ctx.contentResolver
        val collection = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                         else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = cr.insert(collection, values) ?: error("MediaStore insert failed")
        return try {
            val out = cr.openOutputStream(uri)!!.buffered(1 shl 20)
            out.use { conn!!.download(o.handle, Counting(it, onBytes)) }
            val tagged = geoTag(uri, o)
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            tagged
        } catch (e: Exception) { cr.delete(uri, null, null); throw e } // never leave a half file
    }

    private fun geoTag(uri: Uri, o: Ptp.ObjectInfo): Boolean {
        if (!geoOn || o.ext in VIDEO_EXT) return false
        val p = geo.locate(o.captureDate) ?: return false
        return try {
            if (o.ext == "jpg" || o.ext == "jpeg") {
                ctx.contentResolver.openFileDescriptor(uri, "rw")!!.use { fd ->
                    ExifInterface(fd.fileDescriptor).apply { setGpsInfo(p.toLocation()); saveAttributes() }
                }
            } else geo.writeXmpSidecar(o.filename, p)
            true
        } catch (e: Exception) { false } // tagging must never fail the download itself
    }

    private class Counting(val o: OutputStream, val cb: (Int) -> Unit) : OutputStream() {
        override fun write(b: Int) { o.write(b); cb(1) }
        override fun write(b: ByteArray, off: Int, len: Int) { o.write(b, off, len); cb(len) }
        override fun flush() = o.flush()
        override fun close() = o.close()
    }

    private fun handleEvents(events: List<Eos.Event>) {
        for (e in events) when (e) {
            is Eos.Event.Prop -> {
                val old = eosProps[e.code]
                if (lastSet?.first == e.code) { log("camera -> 0x%X = 0x%X".format(e.code, e.value)); lastSet = null }
                else if (old != null && old != e.value) log("changed 0x%X: 0x%X -> 0x%X".format(e.code, old, e.value) + if (e.raw.length > 8) " raw=" + e.raw.take(96) else "")  // traces a body-side change to its property
                // Long structured values (focus info, AF points…) can change beyond their first 4 bytes: log those too.
                if (e.raw.length > 8 && rawSeen.put(e.code, e.raw).let { it != null && it != e.raw } && old == e.value)
                    log("changed(detail) 0x%X: %s".format(e.code, e.raw.take(48)))
                eosProps[e.code] = e.value
                eosRaw[e.code] = e.raw
            }
            is Eos.Event.Avail -> {
                val prev = eosAvail[e.code]
                if (prev != null && prev != e.values) log("choices 0x%X now [%s]".format(e.code, e.values.joinToString(",") { "%X".format(it) }.take(60)))
                eosAvail[e.code] = e.values
            }
            is Eos.Event.Added -> refreshAfterShot()
            is Eos.Event.Other -> { val n = otherSeen.merge(e.type to e.hex, 1, Int::plus) ?: 1; if (n <= 2) log("event 0x%X %s".format(e.type, e.hex)) }
        }
    }

    fun openRemote() {
        val c = conn ?: return
        remoteOpen = true; remoteStatus = ctx.t(R.string.remote_entering); eosProps.clear(); eosRaw.clear(); eosAvail.clear(); lockedProps.clear(); remoteLog.clear(); lastSet = null; otherSeen.clear(); rawSeen.clear()
        pollJob = viewModelScope.launch(Dispatchers.IO) {
            var restarts = 0
            try {
                while (isActive) {
                    try {
                        lock.withLock { eos = CanonRemote(c, deviceOps).also { it.enter() } }
                        if (restarts == 0) remoteStatus = ctx.t(R.string.remote_waiting)
                        var fails = 0
                        while (isActive) {
                            try {
                                handleEvents(lock.withLock { eos!!.poll() })
                                fails = 0
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {          // one bad poll (camera busy, USB hiccup) must not end the session
                                log("poll error #${++fails}: ${e.message}")
                                if (fails >= 4) throw e
                                delay(700); continue
                            }
                            if (eosProps.isNotEmpty() && remoteStatus == ctx.t(R.string.remote_waiting)) remoteStatus = ""
                            delay(400)
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        if (++restarts > 3) { remoteStatus = ctx.t(R.string.remote_error, e.message ?: ""); break }
                        log("remote session restarting ($restarts): ${e.message}")
                        lock.withLock { runCatching { eos?.exit() } }
                        delay(1000)
                    }
                }
            } finally { withContext(NonCancellable) { lock.withLock { runCatching { eos?.exit() }; eos = null } } }
        }
    }

    /** Image quality is a structure, so check the camera's own report of it afterwards rather than a single number. */
    fun setQuality(es: List<Eos.Fmt>) {
        viewModelScope.launch(Dispatchers.IO) {
            val want = Eos.formatRaw(es)
            try {
                val r = eos ?: run { remoteStatus = ctx.t(R.string.remote_error, "session ended"); return@launch }
                remoteStatus = ""
                lock.withLock { r.setImageFormat(es) }
                log("SET quality %s (sent)".format(Eos.formatName(es)))
                repeat(8) { delay(250); if (eosRaw[Eos.P_IMAGE_FORMAT]?.startsWith(want) == true) { log("quality now %s".format(Eos.formatName(es))); return@launch } }
                log("quality: no change seen (camera reports %s)".format(eosRaw[Eos.P_IMAGE_FORMAT]?.take(48)))
                remoteStatus = ctx.t(R.string.remote_rejected, Eos.formatName(es))
            } catch (e: Exception) { log("SET quality failed: ${e.message}"); remoteStatus = ctx.t(R.string.remote_error, e.message ?: "") }
        }
    }

    fun closeRemote() { liveJob?.cancel(); remoteOpen = false; pollJob?.cancel(); pollJob = null }

    fun setProp(code: Int, value: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            lastSet = code to value
            remoteStatus = ""
            try {
                val r = eos
                if (r == null) { log("SET 0x%X skipped: remote session not active".format(code)); remoteStatus = ctx.t(R.string.remote_error, "session ended"); return@launch }
                lock.withLock { r.set(code, value) }
                log("SET 0x%X <- 0x%X : OK".format(code, value))
                if (!awaitValue(code, value)) {
                    log("no change seen; asking camera to re-report 0x%X".format(code))
                    lock.withLock { eos?.readBack(code) }
                    if (!awaitValue(code, value)) {
                        log("still 0x%X; trying plain SetDevicePropValue".format(eosProps[code] ?: -1))
                        lock.withLock { eos?.setStandard(code, value) }
                        val worked = awaitValue(code, value)
                        log(if (worked) "plain set worked" else "plain set: no change either")
                        if (!worked) { remoteStatus = ctx.t(R.string.remote_rejected, Eos.label(code, value)); if (code !in lockedProps) lockedProps.add(code) }
                    }
                }
            }
            catch (e: Exception) { log("SET 0x%X <- 0x%X : %s".format(code, value, e.message)); remoteStatus = ctx.t(R.string.remote_error, e.message ?: "") }
        }
    }

    /** Waits (up to ~1.5 s) for the poll loop to see the camera report [value] for [code]. */
    private suspend fun awaitValue(code: Int, value: Int): Boolean {
        repeat(6) { delay(250); if (eosProps[code] == value) return true }
        return false
    }

    fun shoot() {
        if (shooting) return
        shooting = true
        viewModelScope.launch(Dispatchers.IO) {
            val hold = if (eosProps[Eos.P_DRIVE] in Eos.CONTINUOUS) (burstSeconds * 1000).toLong() else 0L
            try { lock.withLock { eos?.shoot(hold) }; remoteStatus = ctx.t(R.string.remote_shot_ok) }
            catch (e: Exception) { remoteStatus = ctx.t(R.string.remote_error, e.message ?: "") }
            finally { shooting = false }
        }
    }

    /** New frame is on the card: re-sync the list (best effort) so it shows up for download. */
    private fun refreshAfterShot() {
        if (refreshing) return
        refreshing = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                delay(1500)
                lock.withLock {
                    val c = conn ?: return@withLock
                    val all = c.sync(objects.associateBy { it.handle }) { }
                    objects = all.sortedByDescending { it.captureDate }
                    cache?.saveIndex(all)
                }
            } catch (_: Exception) { } finally { refreshing = false }
        }
    }

    override fun onCleared() { ctx.unregisterReceiver(receiver); runCatching { conn?.abort() } }
}
