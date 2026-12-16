package com.canonconnect

import android.app.Application
import android.app.PendingIntent
import android.content.*
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.provider.MediaStore
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.canonconnect.ptp.Ptp
import com.canonconnect.ptp.PtpConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class CameraViewModel(app: Application) : AndroidViewModel(app) {
    private val usb = app.getSystemService(Context.USB_SERVICE) as UsbManager
    private val lock = Mutex() // PTP is strictly one-transaction-at-a-time
    private var conn: PtpConnection? = null

    var status by mutableStateOf("Cắm máy ảnh Canon bằng cáp USB-C (chế độ PTP / Photo import)")
        private set
    var objects by mutableStateOf<List<Ptp.ObjectInfo>>(emptyList()); private set
    val thumbs = mutableStateMapOf<Int, Bitmap>()
    val selected = mutableStateListOf<Int>()
    var busy by mutableStateOf(false); private set

    private val permAction = "com.canonconnect.USB_PERMISSION"
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val dev: UsbDevice? = if (Build.VERSION.SDK_INT >= 33)
                i.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            when (i.action) {
                permAction -> if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) && dev != null) connect(dev)
                                else status = "Chưa được cấp quyền USB"
                UsbManager.ACTION_USB_DEVICE_DETACHED -> disconnect()
            }
        }
    }

    init {
        val f = IntentFilter(permAction).apply { addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED) else app.registerReceiver(receiver, f)
        scan()
    }

    /** Find a still-image (PTP) device and ask for permission. */
    fun scan() {
        val dev = usb.deviceList.values.firstOrNull { d ->
            (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE }
        } ?: return
        if (usb.hasPermission(dev)) { connect(dev); return }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val pi = PendingIntent.getBroadcast(getApplication(), 0, Intent(permAction).setPackage(getApplication<Application>().packageName), flags)
        usb.requestPermission(dev, pi)
    }

    private fun connect(dev: UsbDevice) {
        viewModelScope.launch(Dispatchers.IO) {
            lock.withLock {
                busy = true; status = "Đang kết nối ${dev.productName ?: "camera"}…"
                try {
                    conn?.close()
                    val c = PtpConnection(usb, dev).also { it.open() }
                    conn = c
                    val list = c.listObjects().sortedByDescending { it.captureDate }
                    withContext(Dispatchers.Main) { objects = list; status = "${dev.productName}: ${list.size} tệp" }
                } catch (e: Exception) {
                    status = "Lỗi: ${e.message}"
                } finally { busy = false }
            }
        }
    }

    fun disconnect() {
        runCatching { conn?.close() }; conn = null
        objects = emptyList(); thumbs.clear(); selected.clear()
        status = "Đã ngắt kết nối"
    }

    fun loadThumb(o: Ptp.ObjectInfo) {
        if (thumbs.containsKey(o.handle) || o.thumbSize == 0L) return
        viewModelScope.launch(Dispatchers.IO) {
            lock.withLock {
                val bytes = runCatching { conn?.thumbnail(o.handle) }.getOrNull() ?: return@withLock
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { thumbs[o.handle] = it }
            }
        }
    }

    fun toggle(h: Int) { if (!selected.remove(h)) selected.add(h) }
    fun selectAll() { selected.clear(); selected.addAll(objects.map { it.handle }) }

    /** Download selected files into Pictures/Canon Connect (MediaStore, no storage permission needed). */
    fun downloadSelected() {
        val items = objects.filter { it.handle in selected }
        if (items.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            lock.withLock {
                busy = true
                var ok = 0
                items.forEachIndexed { idx, o ->
                    status = "Đang tải ${idx + 1}/${items.size}: ${o.filename}"
                    try { save(o); ok++ } catch (e: Exception) { status = "Lỗi ${o.filename}: ${e.message}" }
                }
                withContext(Dispatchers.Main) { selected.clear() }
                status = "Đã lưu $ok/${items.size} tệp vào Pictures/Canon Connect"
                busy = false
            }
        }
    }

    private fun save(o: Ptp.ObjectInfo) {
        val video = o.ext in setOf("mp4", "mov", "mxf")
        val mime = when (o.ext) {
            "jpg", "jpeg" -> "image/jpeg"; "heic", "hif" -> "image/heic"
            "cr2" -> "image/x-canon-cr2"; "cr3" -> "image/x-canon-cr3"
            "mp4" -> "video/mp4"; "mov" -> "video/quicktime"
            else -> "application/octet-stream"
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, o.filename)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, (if (video) "Movies" else "Pictures") + "/Canon Connect")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val cr = getApplication<Application>().contentResolver
        val collection = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                         else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = cr.insert(collection, values) ?: error("MediaStore insert failed")
        try {
            cr.openOutputStream(uri)!!.use { conn!!.download(o.handle, it) }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) { cr.delete(uri, null, null); throw e }
    }

    override fun onCleared() {
        getApplication<Application>().unregisterReceiver(receiver)
        runCatching { conn?.close() }
    }
}
