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
import androidx.compose.foundation.rememberScrollState as rememberScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.cameraconnect.canon.Eos
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import com.cameraconnect.ptp.Ptp
import kotlin.math.roundToInt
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
    var showDelete by remember { mutableStateOf(false) }
    if (showDelete) DeleteDialog(vm) { showDelete = false }
    if (showGeo) GeoDialog(vm) { showGeo = false }
    if (vm.remoteOpen) RemoteDialog(vm)
    if (vm.viewerHandle != null) ViewerDialog(vm, shown)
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
                    if (vm.canRemote) TextButton(vm::openRemote) { Text(stringResource(R.string.remote_open)) }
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
                    else Button(vm::downloadSelected, Modifier.weight(1f), enabled = vm.selected.isNotEmpty() && !vm.deleting) {
                        Text(stringResource(R.string.btn_download, vm.selected.size, mb(vm.selectedBytes)))
                    }
                    if (!vm.downloading && vm.selected.isNotEmpty())
                        OutlinedButton({ showDelete = true }, enabled = !vm.deleting) { Text(stringResource(R.string.del_button)) }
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
                    .combinedClickable(onClick = { if (vm.selected.isNotEmpty()) vm.toggle(o.handle) else vm.openViewer(o.handle) },
                        onLongClick = { vm.selectRange(o.handle) })) {
                    vm.thumbs[o.handle]?.let {
                        Image(it.asImageBitmap(), o.filename, Modifier.fillMaxSize().alpha(if (sel) 0.5f else 1f), contentScale = ContentScale.Crop)
                    } ?: Text(o.filename, Modifier.align(Alignment.Center), style = MaterialTheme.typography.labelSmall)
                    Checkbox(sel, { vm.toggle(o.handle) }, Modifier.align(Alignment.TopEnd))
                    if (o.uid in vm.downloaded) Text(stringResource(R.string.badge_downloaded), Modifier.align(Alignment.TopStart).background(Color(0xCC36618E)).padding(horizontal = 4.dp),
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
    var about by remember { mutableStateOf(false) }
    if (about) AboutDialog(activity) { about = false }
    Box {
        TextButton({ open = true }) { Text((cur.ifEmpty { "auto" }).uppercase() + " ▾") }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(text = { Text("ⓘ " + stringResource(R.string.menu_about)) }, onClick = { about = true; open = false })
            DropdownMenuItem(text = { Text(stringResource(R.string.lang_system)) }, onClick = { pick(activity, ""); open = false })
            LocaleHelper.LANGS.forEach { (code, name) ->
                DropdownMenuItem(text = { Text(name + if (code == cur) "  ✓" else "") }, onClick = { pick(activity, code); open = false })
            }
        }
    }
}

private fun pick(a: Activity, code: String) { LocaleHelper.set(a, code); a.recreate() }

@Composable
private fun RemoteDialog(vm: CameraViewModel) {
    Dialog(vm::closeRemote, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScroll()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.remote_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(vm::closeRemote) { Text(stringResource(R.string.remote_close)) }
                }
                LiveSection(vm)
                val modeChoices = vm.eosAvail[Eos.P_AE_SET]?.takeIf { it.size > 1 }
                vm.eosProps[Eos.P_AEMODE]?.let {
                    if (modeChoices != null) ModeRow(vm, modeChoices, it)
                    else if ((vm.eosAvail[Eos.P_AEMODE]?.size ?: 0) > 1) PropRow(stringResource(R.string.remote_mode), Eos.P_AEMODE, vm)
                    else {
                        Row { Text(stringResource(R.string.remote_mode), Modifier.weight(1f)); Text(Eos.label(Eos.P_AEMODE, it), style = MaterialTheme.typography.titleMedium) }
                        Text(stringResource(R.string.remote_mode_hint), style = MaterialTheme.typography.bodySmall)
                    }
                }
                PropRow(stringResource(R.string.remote_iso), Eos.P_ISO, vm)
                PropRow(stringResource(R.string.remote_aperture), Eos.P_APERTURE, vm)
                PropRow(stringResource(R.string.remote_shutter), Eos.P_SHUTTER, vm)
                PropRow(stringResource(R.string.remote_ev), Eos.P_EXPCOMP, vm)
                QualityRow(vm)
                PropRow(stringResource(R.string.remote_wb), Eos.P_WB, vm)
                ColorTempRow(vm)
                StyleSection(vm)
                PropRow(stringResource(R.string.remote_drive), Eos.P_DRIVE, vm, listOf(0, 1, 4, 5, 0x10, 0x11))
                if (vm.eosProps[Eos.P_DRIVE] in Eos.CONTINUOUS) {
                    Text(stringResource(R.string.remote_burst, "%.1f".format(vm.burstSeconds)))
                    Slider(vm.burstSeconds, { vm.burstSeconds = (it * 2).roundToInt() / 2f }, valueRange = 0.5f..5f, steps = 8)
                }
                PropRow(stringResource(R.string.remote_af), Eos.P_AF, vm, listOf(0, 1, 2))
                PropRow(stringResource(R.string.remote_metering), Eos.P_METERING, vm, listOf(1, 3, 4, 5))
                Spacer(Modifier.height(8.dp))
                Button(vm::shoot, Modifier.fillMaxWidth().height(64.dp), enabled = !vm.shooting && vm.eosProps.isNotEmpty()) {
                    Text(stringResource(R.string.remote_shoot), style = MaterialTheme.typography.titleLarge)
                }
                if (vm.remoteStatus.isNotEmpty()) Text(vm.remoteStatus, style = MaterialTheme.typography.bodyMedium)
                DiagSection(vm)
                Text(stringResource(R.string.remote_note), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun PropRow(title: String, prop: Int, vm: CameraViewModel, fallback: List<Int> = emptyList()) {
    var open by remember { mutableStateOf(false) }
    val cur = vm.eosProps[prop]
    val options = Eos.sorted(prop, vm.eosAvail[prop] ?: fallback)
    val locked = prop in vm.lockedProps
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f))
        Box {
            OutlinedButton({ open = true }, enabled = cur != null && options.isNotEmpty() && !locked) { Text(cur?.let { Eos.label(prop, it) } ?: "—") }
            DropdownMenu(open, { open = false }) {
                options.forEach { v -> DropdownMenuItem(text = { Text(Eos.label(prop, v)) }, onClick = { vm.setProp(prop, v); open = false }) }
            }
        }
    }
    if (locked) Text(stringResource(R.string.remote_readonly), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun ColorTempRow(vm: CameraViewModel) {
    val isK = vm.eosProps[Eos.P_WB] == 9
    val k = vm.eosProps[Eos.P_COLORTEMP] ?: 5200
    val avail = vm.eosAvail[Eos.P_COLORTEMP]
    val lo = (avail?.minOrNull() ?: 2500).coerceIn(1500, 5000)
    val hi = (avail?.maxOrNull() ?: 10000).coerceIn(lo + 100, 15000)
    var v by remember(k) { mutableFloatStateOf(k.toFloat().coerceIn(lo.toFloat(), hi.toFloat())) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.remote_ct), Modifier.weight(1f))
        Text("${(v / 100).roundToInt() * 100} K", style = MaterialTheme.typography.titleMedium)
    }
    Slider(v, { v = it }, enabled = isK, valueRange = lo.toFloat()..hi.toFloat(), steps = ((hi - lo) / 100 - 1).coerceAtLeast(0),
        onValueChangeFinished = { vm.setProp(Eos.P_COLORTEMP, (v / 100).roundToInt() * 100) })
    if (!isK) Text(stringResource(R.string.remote_ct_hint), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun ViewerDialog(vm: CameraViewModel, list: List<Ptp.ObjectInfo>) {
    if (list.isEmpty()) return
    val start = list.indexOfFirst { it.handle == vm.viewerHandle }.coerceAtLeast(0)
    val pager = rememberPagerState(start) { list.size }
    var scale by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    LaunchedEffect(pager.settledPage) { scale = 1f; pan = Offset.Zero; list.getOrNull(pager.settledPage)?.let(vm::loadPreview) }

    // keep the image from being dragged out of view
    fun clamp(o: Offset, sc: Float) = Offset(
        o.x.coerceIn(-box.width * (sc - 1f) / 2f, box.width * (sc - 1f) / 2f),
        o.y.coerceIn(-box.height * (sc - 1f) / 2f, box.height * (sc - 1f) / 2f))
    Dialog(vm::closeViewer, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Color.Black) {
            Box(Modifier.fillMaxSize()) {
                HorizontalPager(pager, Modifier.fillMaxSize(), key = { list[it].handle }) { page ->
                    val o = list[page]
                    val bmp = vm.previews[o.handle] ?: vm.thumbs[o.handle]
                    val here = page == pager.currentPage
                    Box(Modifier.fillMaxSize().onSizeChanged { box = it }
                        // One gesture handler for tap-tap, pinch and pan, so they can't steal events from each other.
                        // At 1x a single finger is left alone (the pager swipes); once zoomed, a drag pans.
                        .pointerInput(here) {
                            if (!here) return@pointerInput
                            var lastTapAt = 0L; var lastTapPos = Offset.Zero
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val slop = viewConfiguration.touchSlop
                                var moved = false; var multi = false; var total = Offset.Zero; var lastUp = down.uptimeMillis
                                do {
                                    val ev = awaitPointerEvent()
                                    lastUp = ev.changes.maxOf { it.uptimeMillis }
                                    val fingers = ev.changes.count { it.pressed }
                                    if (fingers >= 2) multi = true
                                    val c = ev.calculateCentroid()   // "unspecified" (NaN) on the finger-lift event
                                    if (fingers > 0 && c.isSpecified) {
                                        val zoom = ev.calculateZoom(); val move = ev.calculatePan()
                                        total += move
                                        if (total.getDistance() > slop) moved = true
                                        if ((multi || moved) && (fingers >= 2 || scale > 1.01f)) {
                                            val center = Offset(size.width / 2f, size.height / 2f)
                                            val ns = (scale * zoom).coerceIn(1f, 8f)
                                            val prev = c - move
                                            pan = if (ns <= 1.01f) Offset.Zero
                                                  else clamp((c - center) - (prev - center - pan) * (ns / scale), ns)
                                            scale = ns
                                            ev.changes.forEach { if (it.positionChanged()) it.consume() }
                                        }
                                    }
                                } while (ev.changes.any { it.pressed })
                                // a quick, still touch is a tap; two close together = double tap (fit <-> 3x at the tapped point)
                                if (!moved && !multi && lastUp - down.uptimeMillis < 300) {
                                    if (lastUp - lastTapAt < 350 && (down.position - lastTapPos).getDistance() < 120f) {
                                        lastTapAt = 0L
                                        if (scale > 1.05f) { scale = 1f; pan = Offset.Zero }
                                        else { val ctr = Offset(size.width / 2f, size.height / 2f); scale = 3f; pan = clamp((ctr - down.position) * 2f, 3f) }
                                    } else { lastTapAt = lastUp; lastTapPos = down.position }
                                }
                            }
                        }) {
                        if (bmp != null) Image(bmp.asImageBitmap(), o.filename,
                            Modifier.fillMaxSize()
                                .graphicsLayer { if (here) { scaleX = scale; scaleY = scale; translationX = pan.x.takeIf { it.isFinite() } ?: 0f; translationY = pan.y.takeIf { it.isFinite() } ?: 0f } },
                            contentScale = ContentScale.Fit)
                        else Text(o.filename, Modifier.align(Alignment.Center), color = Color.White)
                        val state = when {
                            vm.previews.containsKey(o.handle) -> null
                            o.handle in vm.previewFailed -> stringResource(if (o.ext in setOf("mov", "mp4", "mxf", "avi", "mts", "m2ts", "mpg")) R.string.viewer_video else R.string.viewer_failed)
                            else -> stringResource(R.string.viewer_loading)
                        }
                        if (state != null) Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp).background(Color(0x99000000)).padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (o.handle !in vm.previewFailed) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                            Text(state, color = Color.White, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                val cur = list[pager.currentPage.coerceIn(0, list.lastIndex)]
                val sel = cur.handle in vm.selected
                Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color(0x99000000)).padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(vm::closeViewer) { Text(stringResource(R.string.remote_close), color = Color.White) }
                    Column(Modifier.weight(1f)) {
                        Text(cur.filename, color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                        Text("${pager.currentPage + 1}/${list.size} · ${cur.ext.uppercase()} · ${mb(cur.size)}", color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                    FilledTonalButton({ vm.toggle(cur.handle) }) { Text(stringResource(if (sel) R.string.viewer_selected else R.string.viewer_select)) }
                }
            }
        }
    }
}

/** Built-in Picture Styles as one-tap chips (the camera's own list when it reports one). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StyleSection(vm: CameraViewModel) {
    val code0 = Eos.detectStyleProp(vm.eosAvail)
    val cur = vm.eosProps[code0]
    val reported = vm.eosAvail[code0]?.takeIf { it.isNotEmpty() }?.distinct()
    val known = Eos.STYLES.keys.toList()
    val ordered = if (reported == null) known else known.filter { it in reported } + reported.filter { it !in known }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.remote_style), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (ordered + listOfNotNull(cur).filter { it !in ordered }).forEach { code ->
                FilterChip(cur == code, { vm.setProp(code0, code) }, { Text(Eos.label(Eos.P_STYLE, code)) })
            }
        }
    }
}

/** What the camera actually reports, so odd behaviour can be diagnosed from a screenshot. */
@Composable
private fun DiagSection(vm: CameraViewModel) {
    var open by remember { mutableStateOf(false) }
    val clip = LocalClipboardManager.current
    TextButton({ open = !open }) { Text(stringResource(R.string.remote_diag) + if (open) " ▴" else " ▾") }
    if (open) {
        val text = buildString {
            append("style prop = 0x%X\n".format(Eos.detectStyleProp(vm.eosAvail)))
            (vm.eosProps.keys + vm.eosAvail.keys).toSortedSet().forEach { c ->
                append("0x%X = %s".format(c, vm.eosProps[c]?.let { "0x%X".format(it) } ?: "-"))
                vm.eosAvail[c]?.let { l -> append("  [" + l.joinToString(",") { "%X".format(it) } + "]") }
                append("\n")
            }
            append("--- log\n"); vm.remoteLog.forEach { append(it).append("\n") }
        }
        Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ clip.setText(AnnotatedString(text)) }) { Text(stringResource(R.string.remote_copy)) }
            OutlinedButton(vm::clearLog) { Text(stringResource(R.string.remote_clear)) }
        }
        var note by remember { mutableStateOf("") }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(note, { note = it }, Modifier.weight(1f), singleLine = true, label = { Text(stringResource(R.string.remote_note_hint)) })
            Button({ vm.logNote(note); note = "" }, enabled = note.isNotBlank()) { Text(stringResource(R.string.remote_note_add)) }
        }
    }
}

@Composable
private fun DeleteDialog(vm: CameraViewModel, onClose: () -> Unit) {
    var cam by remember { mutableStateOf(vm.canDeleteOnCamera) }
    var ph by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.del_title, vm.selected.size)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(cam, { cam = it }, enabled = vm.canDeleteOnCamera); Text(stringResource(R.string.del_camera))
                }
                if (!vm.canDeleteOnCamera) Text(stringResource(R.string.del_no_camera), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(ph, { ph = it }); Text(stringResource(R.string.del_phone)) }
                if (cam && vm.selectedNotDownloaded > 0)
                    Text(stringResource(R.string.del_not_downloaded, vm.selectedNotDownloaded), color = MaterialTheme.colorScheme.error)
                Text(stringResource(R.string.del_irreversible), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton({ vm.deleteSelected(cam, ph); onClose() }, enabled = cam || ph) {
                Text(stringResource(R.string.del_confirm), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.btn_cancel)) } },
    )
}

/** Shooting mode (P/Tv/Av/M…): shown by 0xD105, changed by writing 0xD138 on bodies that allow it. */
@Composable
private fun ModeRow(vm: CameraViewModel, choices: List<Int>, current: Int) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.remote_mode), Modifier.weight(1f))
        Box {
            OutlinedButton({ open = true }) { Text(Eos.label(Eos.P_AEMODE, current)) }
            DropdownMenu(open, { open = false }) {
                Eos.sorted(Eos.P_AE_SET, choices).forEach { v ->
                    DropdownMenuItem(text = { Text(Eos.label(Eos.P_AE_SET, v)) }, onClick = { vm.setProp(Eos.P_AE_SET, v); open = false })
                }
            }
        }
    }
}

/** Live view from the camera plus manual-focus steps. */
@Composable
private fun LiveSection(vm: CameraViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(vm::toggleLive, enabled = vm.eosProps.isNotEmpty()) {
            Text(stringResource(if (vm.liveOn) R.string.remote_live_stop else R.string.remote_live))
        }
        if (vm.liveOn) {
            val f = vm.liveFrame
            if (f != null) Image(f.asImageBitmap(), null, Modifier.fillMaxWidth().aspectRatio(f.width / f.height.toFloat()), contentScale = ContentScale.Fit)
            else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Text(stringResource(R.string.remote_live_wait), style = MaterialTheme.typography.bodySmall)
            }
            Text(stringResource(R.string.remote_focus), style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("◂◂◂" to 3, "◂◂" to 2, "◂" to 1, "▸" to 0x8001, "▸▸" to 0x8002, "▸▸▸" to 0x8003).forEach { (label, code) ->
                    OutlinedButton({ vm.focusStep(code) }, Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) { Text(label) }
                }
            }
        }
    }
}

private const val AUTHOR = "Lê Nguyễn Hoàng"
private const val REPO = "github.com/hoangvkhk-pixel/Canon-EOS-connect"

@Composable
private fun AboutDialog(activity: Activity, onClose: () -> Unit) {
    val version = runCatching { activity.packageManager.getPackageInfo(activity.packageName, 0).versionName }.getOrNull() ?: ""
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.about_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.about_version, version), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.about_author, AUTHOR), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.about_desc), style = MaterialTheme.typography.bodyMedium)
                Text(REPO, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClose) { Text(stringResource(R.string.remote_close)) } },
    )
}

/** Image quality (JPEG/RAW sizes), decoded from the camera's own structure. */
@Composable
private fun QualityRow(vm: CameraViewModel) {
    var open by remember { mutableStateOf(false) }
    val raw = vm.eosRaw[Eos.P_IMAGE_FORMAT]
    val current = raw?.let { Eos.decodeFormat(it) }?.let { Eos.formatName(it) } ?: "—"
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.remote_quality), Modifier.weight(1f))
        Box {
            OutlinedButton({ open = true }, enabled = raw != null) { Text(current) }
            DropdownMenu(open, { open = false }) {
                Eos.FORMAT_PRESETS.forEach { p ->
                    DropdownMenuItem(text = { Text(Eos.formatName(p)) }, onClick = { vm.setQuality(p); open = false })
                }
            }
        }
    }
}
