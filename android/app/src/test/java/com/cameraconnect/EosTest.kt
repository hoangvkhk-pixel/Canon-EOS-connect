package com.cameraconnect

import com.cameraconnect.canon.Eos
import com.cameraconnect.ptp.Ptp
import org.junit.Assert.assertEquals
import org.junit.Test

class EosTest {
    @Test fun isoLabels() {
        assertEquals("100", Eos.label(Eos.P_ISO, 0x48)); assertEquals("6400", Eos.label(Eos.P_ISO, 0x78))
        assertEquals("Auto", Eos.label(Eos.P_ISO, 0))
    }
    @Test fun apertureLabels() {
        assertEquals("f/2.0", Eos.label(Eos.P_APERTURE, 0x18)); assertEquals("f/5.6", Eos.label(Eos.P_APERTURE, 0x30))
        assertEquals("f/8.0", Eos.label(Eos.P_APERTURE, 0x38))
    }
    @Test fun shutterLabels() {
        assertEquals("1/60", Eos.label(Eos.P_SHUTTER, 0x68)); assertEquals("1/8000", Eos.label(Eos.P_SHUTTER, 0xA0))
        assertEquals("1\"", Eos.label(Eos.P_SHUTTER, 0x38)); assertEquals("30\"", Eos.label(Eos.P_SHUTTER, 0x10))
    }
    @Test fun expComp() { assertEquals("+1.0 EV", Eos.label(Eos.P_EXPCOMP, 8)); assertEquals("-0.5 EV", Eos.label(Eos.P_EXPCOMP, 0xFC)) }

    @Test fun parsesEvents() {
        val b = Ptp.buf(16 + 28 + 8)
        b.putInt(16); b.putInt(Eos.EV_PROP_CHANGED); b.putInt(Eos.P_ISO); b.putInt(0x60)
        b.putInt(28); b.putInt(Eos.EV_AVAIL_CHANGED); b.putInt(Eos.P_ISO); b.putInt(4); b.putInt(3)
        b.putShort(0x48); b.putShort(0x50); b.putShort(0x60); b.putShort(0)       // 3 UINT16 values (+pad)
        b.putInt(8); b.putInt(0)
        val ev = Eos.parseEvents(b.array())
        (ev[0] as Eos.Event.Prop).let { assertEquals(Eos.P_ISO, it.code); assertEquals(0x60, it.value) }
        assertEquals(Eos.Event.Avail(Eos.P_ISO, listOf(0x48, 0x50, 0x60)), ev[1]); assertEquals(2, ev.size)
    }

    @Test fun parsesFourByteAvailEntries() {   // regression: 4-byte entries were read as 2-byte → bogus zeros between values
        val b = Ptp.buf(8 + 12 + 5 * 4)
        b.putInt(8 + 12 + 5 * 4); b.putInt(Eos.EV_AVAIL_CHANGED); b.putInt(Eos.P_EXPCOMP); b.putInt(4); b.putInt(5)
        listOf(0xD8, 0x00, 0xFD, 0x03, 0x28).forEach { b.putInt(it) }
        val ev = Eos.parseEvents(b.array())[0] as Eos.Event.Avail
        assertEquals(listOf(0xD8, 0, 0xFD, 3, 0x28), ev.values)
        assertEquals(listOf(0xD8, 0xFD, 0, 3, 0x28), Eos.sorted(Eos.P_EXPCOMP, ev.values))
        assertEquals("-5.0 EV", Eos.label(Eos.P_EXPCOMP, 0xD8))
    }

    @Test fun detectsStylePropByItsChoices() {
        val avail = mapOf(Eos.P_SHUTTER to listOf(0x80, 0x83, 0x85, 0x23, 0x20), 0xD1AB to listOf(0x81, 0x82, 0x83, 0x21, 0x22))
        assertEquals(0xD1AB, Eos.detectStyleProp(avail))
        assertEquals(Eos.P_STYLE, Eos.detectStyleProp(mapOf(Eos.P_ISO to listOf(0x48, 0x50, 0x80, 0x88))))
    }

    @Test fun driveAfMeteringLabels() {
        assertEquals("Single", Eos.label(Eos.P_DRIVE, 0)); assertEquals("Self-timer 2 s", Eos.label(Eos.P_DRIVE, 0x11))
        assertEquals("AI Servo", Eos.label(Eos.P_AF, 1)); assertEquals("Evaluative", Eos.label(Eos.P_METERING, 3))
        assertEquals(0xD110, Eos.P_STYLE)
    }

    @Test fun exposureModeSetterUsesModeNames() {
        assertEquals("P", Eos.label(Eos.P_AE_SET, 0)); assertEquals("Tv", Eos.label(Eos.P_AE_SET, 1))
        assertEquals("Av", Eos.label(Eos.P_AE_SET, 2)); assertEquals("M", Eos.label(Eos.P_AE_SET, 3))
        assertEquals("Bulb", Eos.label(Eos.P_AE_SET, 4)); assertEquals("C1", Eos.label(Eos.P_AE_SET, 7))
    }

    @Test fun imageQualityMatchesRealCameraPayloads() {
        // payloads copied from a Canon 7D diagnostics log
        val raw = "0100000010000000060000000000000004000000"
        assertEquals("RAW", Eos.formatName(Eos.decodeFormat(raw)!!))
        assertEquals("M-RAW", Eos.formatName(Eos.decodeFormat("0100000010000000060000000100000004000000")!!))
        assertEquals("S-RAW", Eos.formatName(Eos.decodeFormat("0100000010000000060000000200000004000000")!!))
        assertEquals("JPEG L Fine", Eos.formatName(Eos.decodeFormat("0100000010000000010000000000000003000000")!!))
        assertEquals("JPEG M Normal", Eos.formatName(Eos.decodeFormat("0100000010000000010000000100000002000000")!!))
        assertEquals(raw, Eos.formatRaw(listOf(Eos.Fmt(6, 0, 4))))
        assertEquals("0100000010000000010000000100000003000000", Eos.formatRaw(listOf(Eos.Fmt(1, 1, 3))))
    }
}
