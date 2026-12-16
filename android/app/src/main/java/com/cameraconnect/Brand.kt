package com.cameraconnect

import android.hardware.usb.UsbDevice

/** Camera makers identified by USB vendor id. All of them speak standard PTP/MTP (USB still-image class 6). */
enum class Brand(val label: String, val vid: Int, val tip: String) {
    CANON("Canon", 0x04A9, "Canon: dòng EOS DSLR (1D X, 5D, 7D, 90D…) cắm là dùng. Dòng EOS R: Menu → Kết nối → chọn Photo import / PTP."),
    NIKON("Nikon", 0x04B0, "Nikon: Menu cài đặt → USB → chọn MTP/PTP (không chọn Mass Storage). Z: tắt 'Power delivery' nếu máy không nhận."),
    SONY("Sony", 0x054C, "Sony: Setup → USB → USB Connection → chọn MTP (không dùng Mass Storage hoặc PC Remote)."),
    FUJIFILM("Fujifilm", 0x04CB, "Fujifilm: Menu → Connection Setting → USB Mode → chọn USB Card Reader hoặc PTP/MTP tuỳ model; dùng PTP/MTP (không dùng RAW CONV./Tether)."),
    OTHER("Camera", -1, "");

    companion object {
        fun of(d: UsbDevice) = values().firstOrNull { it.vid == d.vendorId } ?: OTHER
        val helpText get() = values().filter { it.tip.isNotEmpty() }.joinToString("\n\n") { it.tip }
    }
}
