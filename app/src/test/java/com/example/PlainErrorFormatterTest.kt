package com.example

import com.example.usb.PlainErrorFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlainErrorFormatterTest {

    @Test
    fun mapsUsbDetachToPlainMessage() {
        assertEquals(
            "USB disconnected. Check the cable and the OTG connection.",
            PlainErrorFormatter.toPlainMessage("USB detached: ENODEV on controlTransfer ret=-1"),
        )
    }

    @Test
    fun mapsUsbIoErrorToPlainMessage() {
        val msg = PlainErrorFormatter.toPlainMessage("bulkTransfer failed with IOException ret=-1")
        assertTrue(msg.contains("USB dongle"))
        assertTrue(msg.contains("OTG"))
    }

    @Test
    fun mapsWrongPasswordAndDhcpAndRateLimitAndOffline() {
        assertTrue(PlainErrorFormatter.toPlainMessage("M3 MIC fail during WPA2 handshake").contains("password"))
        assertTrue(PlainErrorFormatter.toPlainMessage("DHCP offer timed out after 8s").contains("IP address"))
        assertTrue(PlainErrorFormatter.toPlainMessage("GitHub HTTP 429 rate limit exceeded").contains("GitHub"))
        assertTrue(PlainErrorFormatter.toPlainMessage("java.net.UnknownHostException: api.github.com").contains("internet"))
    }

    @Test
    fun mapsSigningConflictAndStorageAndPermission() {
        assertTrue(PlainErrorFormatter.toPlainMessage("STATUS_FAILURE_CONFLICT: different key").contains("Uninstall"))
        assertTrue(PlainErrorFormatter.toPlainMessage("STATUS_FAILURE_STORAGE").contains("storage"))
        assertTrue(PlainErrorFormatter.toPlainMessage("USB permission denied by user").contains("permission"))
    }

    @Test
    fun keepsShortPlainMessagesAndHidesNoisyRawCodes() {
        assertEquals(
            "Cancelled by user.",
            PlainErrorFormatter.toPlainMessage("Cancelled by user."),
        )
        assertEquals(
            "Connection error occurred. Open Diagnostics for technical details.",
            PlainErrorFormatter.toPlainMessage("STATUS_FAILURE_UNKNOWN 0xDEADBEEF IllegalStateException at line 99"),
        )
    }
}
