package com.canonconnect

import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private val vm: CameraViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Screen(vm) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) vm.scan()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Screen(vm: CameraViewModel) {
    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Canon Connect") }, actions = {
                TextButton(onClick = vm::scan) { Text("Quét") }
                TextButton(onClick = vm::selectAll, enabled = vm.objects.isNotEmpty()) { Text("Chọn tất cả") }
            })
        },
        bottomBar = {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(vm.status, style = MaterialTheme.typography.bodySmall)
                Button(
                    onClick = vm::downloadSelected,
                    enabled = vm.selected.isNotEmpty() && !vm.busy,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                ) { Text("Tải ${vm.selected.size} tệp về điện thoại") }
            }
        },
    ) { pad ->
        LazyVerticalGrid(GridCells.Adaptive(110.dp), Modifier.padding(pad), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(vm.objects, key = { it.handle }) { o ->
                LaunchedEffect(o.handle) { vm.loadThumb(o) }
                val sel = o.handle in vm.selected
                Box(Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant).clickable { vm.toggle(o.handle) }) {
                    vm.thumbs[o.handle]?.let {
                        Image(it.asImageBitmap(), o.filename, Modifier.fillMaxSize().alpha(if (sel) 0.5f else 1f), contentScale = ContentScale.Crop)
                    } ?: Text(o.filename, Modifier.align(Alignment.Center), style = MaterialTheme.typography.labelSmall)
                    if (sel) Checkbox(true, null, Modifier.align(Alignment.TopEnd))
                    Text(o.ext.uppercase(), Modifier.align(Alignment.BottomStart).padding(4.dp), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
