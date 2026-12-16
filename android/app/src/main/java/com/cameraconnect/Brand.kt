package com.cameraconnect

import android.hardware.usb.UsbDevice

/** Camera makers identified by USB vendor id. All of them speak standard PTP/MTP (USB still-image class 6). */
enum class Brand(val label: String, val vid: Int, @androidx.annotation.StringRes val tip: Int) {
    CANON("Canon", 0x04A9, R.string.tip_canon),
    NIKON("Nikon", 0x04B0, R.string.tip_nikon),
    SONY("Sony", 0x054C, R.string.tip_sony),
    FUJIFILM("Fujifilm", 0x04CB, R.string.tip_fuji),
    OTHER("Camera", -1, 0);

    companion object {
        fun of(d: UsbDevice) = values().firstOrNull { it.vid == d.vendorId } ?: OTHER
        fun helpText(c: android.content.Context) = values().filter { it.tip != 0 }.joinToString("\n\n") { c.t(it.tip) }
    }
}
