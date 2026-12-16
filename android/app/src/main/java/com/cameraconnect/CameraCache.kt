package com.cameraconnect

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.cameraconnect.ptp.Ptp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Per-camera on-disk memory (keyed by serial number): the file index, thumbnails, and which files
 * were already saved to the phone. Lets a re-plug show everything instantly and fetch only what's new.
 */
class CameraCache(ctx: Context, key: String) {
    private val dir = File(ctx.filesDir, "cache/" + key.replace(Regex("[^A-Za-z0-9_.-]"), "_")).apply { mkdirs() }
    private val thumbDir = File(dir, "thumbs").apply { mkdirs() }
    private val previewDir = File(dir, "previews").apply { mkdirs() }
    private val indexFile = File(dir, "index.json")
    private val doneFile = File(dir, "downloaded.txt")

    fun loadIndex(): List<Ptp.ObjectInfo> = runCatching {
        val a = JSONArray(indexFile.readText())
        (0 until a.length()).map { a.getJSONObject(it).let { j ->
            Ptp.ObjectInfo(j.getInt("h"), j.getInt("s"), j.getInt("f"), j.getLong("z"), j.getLong("t"),
                j.getInt("w"), j.getInt("ht"), j.getInt("p"), j.getString("n"), j.getString("d"))
        } }
    }.getOrDefault(emptyList())

    fun saveIndex(list: List<Ptp.ObjectInfo>) {
        val a = JSONArray()
        list.forEach { o -> a.put(JSONObject().put("h", o.handle).put("s", o.storageId).put("f", o.format).put("z", o.size)
            .put("t", o.thumbSize).put("w", o.width).put("ht", o.height).put("p", o.parent).put("n", o.filename).put("d", o.captureDate)) }
        val tmp = File(dir, "index.tmp"); tmp.writeText(a.toString()); tmp.renameTo(indexFile)
        // drop thumbnails of files no longer on the camera
        val keep = list.map { it.uid + ".jpg" }.toHashSet()
        thumbDir.listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
        previewDir.listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
    }

    fun loadDownloaded(): Set<String> = runCatching { doneFile.readLines().filter { it.isNotBlank() }.toSet() }.getOrDefault(emptySet())
    fun unmarkDownloaded(uid: String) {
        doneFile.writeText(loadDownloaded().filter { it != uid }.joinToString("\n", postfix = "\n"))
    }
    fun markDownloaded(uid: String) { doneFile.appendText(uid + "\n") }

    fun readThumb(o: Ptp.ObjectInfo): Bitmap? = File(thumbDir, o.uid + ".jpg").takeIf { it.exists() }
        ?.let { BitmapFactory.decodeFile(it.path) }
    fun readPreview(o: Ptp.ObjectInfo): Bitmap? = File(previewDir, o.uid + ".jpg").takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
    fun writePreview(o: Ptp.ObjectInfo, b: Bitmap) {
        File(previewDir, o.uid + ".jpg").outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        // keep the on-disk preview cache bounded (oldest first)
        val files = previewDir.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total > (200L shl 20)) for (f in files.sortedBy { it.lastModified() }) { if (total <= (150L shl 20)) break; total -= f.length(); f.delete() }
    }
    fun writeThumb(o: Ptp.ObjectInfo, jpeg: ByteArray) { File(thumbDir, o.uid + ".jpg").writeBytes(jpeg) }
}
