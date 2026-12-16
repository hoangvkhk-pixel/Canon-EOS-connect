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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import android.app.Activity

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(LocaleHelper.wrap(newBase))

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
                TopAppBar(title = { Text(stringResource(R.string.app_name)) }, actions = {
                    TextButton(onClick = { showGeo = true }) { Text(stringResource(if (vm.geoOn) R.string.action_location_on else R.string.action_location)) }
                    TextButton(onClick = vm::scan) { Text(stringResource(R.string.action_scan)) }
                    LanguageMenu()
                })
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Filter.values().forEach { f -> FilterChip(vm.filter == f, { vm.filter = f }, { Text(stringResource(f.label)) }) }
                    FilterChip(vm.onlyNew, { vm.onlyNew = !vm.onlyNew }, { Text(stringResource(R.string.filter_new, vm.newCount)) })
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(vm::selectNew, enabled = shown.isNotEmpty()) { Text(stringResource(R.string.action_select_new)) }
                    TextButton(vm::selectVisible, enabled = shown.isNotEmpty()) { Text(stringResource(R.string.action_select_all)) }
                    TextButton(vm::clearSelection, enabled = vm.selected.isNotEmpty()) { Text(stringResource(R.string.action_clear)) }
                }
            }
        },
        bottomBar = {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                if (vm.downloading) LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth())
                else if (vm.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(vm.status, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (vm.downloading) Button(vm::cancelDownload, Modifier.weight(1f)) { Text(stringResource(R.string.btn_cancel)) }
                    else Button(vm::downloadSelected, Modifier.weight(1f), enabled = vm.selected.isNotEmpty()) {
                        Text(stringResource(R.string.btn_download, vm.selected.size, mb(vm.selectedBytes)))
                    }
                }
            }
        },
    ) { pad ->
        if (shown.isEmpty() && !vm.loading && vm.objects.isEmpty()) {
            Column(Modifier.padding(pad).padding(16.dp)) {
                Text(stringResource(R.string.help_title), style = MaterialTheme.typography.titleMedium)
                Text(Brand.helpText(LocalContext.current), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.help_cable), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)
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
                    else if (o.uid in vm.downloaded) Text(stringResource(R.string.badge_downloaded), Modifier.align(Alignment.TopEnd).background(Color(0xCC36618E)).padding(horizontal = 4.dp),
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
        title = { Text(stringResource(R.string.geo_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.geo_switch), Modifier.weight(1f))
                    Switch(vm.geoOn, vm::enableGeo)
                }
                Text(vm.geoInfo, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ pickFolder.launch(null) }) { Text(stringResource(R.string.geo_folder)) }
                    OutlinedButton({ pickFiles.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.geo_files)) }
                }
                TextButton(vm::clearGeo) { Text(stringResource(R.string.geo_clear)) }
                OutlinedTextField(tz, { tz = it }, label = { Text(stringResource(R.string.geo_tz)) }, singleLine = true)
                OutlinedTextField(shift, { shift = it }, label = { Text(stringResource(R.string.geo_shift)) }, singleLine = true)
                Text(stringResource(R.string.geo_note), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton({
                vm.setGeoClock(((tz.toDoubleOrNull() ?: 0.0) * 60).toInt(), shift.toIntOrNull() ?: 0); onClose()
            }) { Text(stringResource(R.string.done)) }
        },
    )
}

@Composable
private fun LanguageMenu() {
    val activity = LocalContext.current as Activity
    var open by remember { mutableStateOf(false) }
    val cur = LocaleHelper.current(activity)
    Box {
        TextButton({ open = true }) { Text((cur.ifEmpty { "auto" }).uppercase() + " ▾") }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.lang_system)) }, onClick = { pick(activity, ""); open = false })
            LocaleHelper.LANGS.forEach { (code, name) ->
                DropdownMenuItem(text = { Text(name + if (code == cur) "  ✓" else "") }, onClick = { pick(activity, code); open = false })
            }
        }
    }
}

private fun pick(a: Activity, code: String) { LocaleHelper.set(a, code); a.recreate() }
