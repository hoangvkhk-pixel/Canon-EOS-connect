package com.cameraconnect

import android.Manifest
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private val vm: CameraViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33)
            registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent { MaterialTheme { Screen(vm) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) vm.scan()
    }
}

private fun mb(b: Long) = if (b >= 1L shl 30) "%.1f GB".format(b / 1073741824.0) else "%.1f MB".format(b / 1048576.0)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun Screen(vm: CameraViewModel) {
    val shown = vm.visible
    var showGeo by remember { mutableStateOf(false) }
    if (showGeo) GeoDialog(vm) { showGeo = false }
    Scaffold(
        topBar = {
            Column {
                TopAppBar(title = { Text("Camera Connect") }, actions = {
                    TextButton(onClick = { showGeo = true }) { Text(if (vm.geoOn) "Vị trí ✓" else "Vị trí") }
                    TextButton(onClick = vm::scan) { Text("Quét") }
                })
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Filter.values().forEach { f -> FilterChip(vm.filter == f, { vm.filter = f }, { Text(f.label) }) }
                    FilterChip(vm.onlyNew, { vm.onlyNew = !vm.onlyNew }, { Text("Chưa tải (${vm.newCount})") })
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(vm::selectNew, enabled = shown.isNotEmpty()) { Text("Chọn ảnh mới") }
                    TextButton(vm::selectVisible, enabled = shown.isNotEmpty()) { Text("Chọn hết") }
                    TextButton(vm::clearSelection, enabled = vm.selected.isNotEmpty()) { Text("Bỏ chọn") }
                }
            }
        },
        bottomBar = {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                if (vm.downloading) LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth())
                else if (vm.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(vm.status, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (vm.downloading) Button(vm::cancelDownload, Modifier.weight(1f)) { Text("Hủy") }
                    else Button(vm::downloadSelected, Modifier.weight(1f), enabled = vm.selected.isNotEmpty()) {
                        Text("Tải ${vm.selected.size} tệp (${mb(vm.selectedBytes)})")
                    }
                }
            }
        },
    ) { pad ->
        if (shown.isEmpty() && !vm.loading && vm.objects.isEmpty()) {
            Column(Modifier.padding(pad).padding(16.dp)) {
                Text("Cách kết nối", style = MaterialTheme.typography.titleMedium)
                Text(Brand.helpText, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
                Text("Dùng cáp USB-C ↔ USB-C. Nếu máy chỉ có cổng micro/mini USB, dùng cáp OTG.", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)
            }
        } else
        LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.padding(pad), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(shown, key = { it.handle }) { o ->
                LaunchedEffect(o.handle) { vm.loadThumb(o) }
                val sel = o.handle in vm.selected
                Box(Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant)
                    .combinedClickable(onClick = { vm.toggle(o.handle) }, onLongClick = { vm.selectRange(o.handle) })) {
                    vm.thumbs[o.handle]?.let {
                        Image(it.asImageBitmap(), o.filename, Modifier.fillMaxSize().alpha(if (sel) 0.5f else 1f), contentScale = ContentScale.Crop)
                    } ?: Text(o.filename, Modifier.align(Alignment.Center), style = MaterialTheme.typography.labelSmall)
                    if (sel) Checkbox(true, null, Modifier.align(Alignment.TopEnd))
                    else if (o.uid in vm.downloaded) Text("✓ đã tải", Modifier.align(Alignment.TopEnd).background(Color(0xCC36618E)).padding(horizontal = 4.dp),
                        style = MaterialTheme.typography.labelSmall, color = Color.White)
                    Text("${o.ext.uppercase()} · ${mb(o.size)}", Modifier.align(Alignment.BottomStart).background(Color(0x99000000)).padding(horizontal = 4.dp),
                        style = MaterialTheme.typography.labelSmall, color = Color.White)
                }
            }
        }
    }
}

@Composable
private fun GeoDialog(vm: CameraViewModel, onClose: () -> Unit) {
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(vm::addGeoSource) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { it.forEach(vm::addGeoSource) }
    var tz by remember { mutableStateOf((vm.geoTz / 60.0).toString().removeSuffix(".0")) }
    var shift by remember { mutableStateOf(vm.geoShift.toString()) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Gắn vị trí từ GPSLogger") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Gắn vị trí khi tải", Modifier.weight(1f))
                    Switch(vm.geoOn, vm::enableGeo)
                }
                Text(vm.geoInfo, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ pickFolder.launch(null) }) { Text("Thư mục GPX") }
                    OutlinedButton({ pickFiles.launch(arrayOf("*/*")) }) { Text("File GPX") }
                }
                TextButton(vm::clearGeo) { Text("Xóa danh sách GPX") }
                OutlinedTextField(tz, { tz = it }, label = { Text("Múi giờ đồng hồ máy ảnh (UTC+, vd 7)") }, singleLine = true)
                OutlinedTextField(shift, { shift = it }, label = { Text("Đồng hồ máy ảnh chậm (giây, âm nếu nhanh)") }, singleLine = true)
                Text("Ảnh JPG ghi thẳng vào EXIF. RAW lưu file .xmp trong Documents/Camera Connect. Video chưa hỗ trợ.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton({
                vm.setGeoClock(((tz.toDoubleOrNull() ?: 0.0) * 60).toInt(), shift.toIntOrNull() ?: 0); onClose()
            }) { Text("Xong") }
        },
    )
}
