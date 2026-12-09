package com.example

import com.example.usb.Mt7601uProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Mt7601uProtocolTest {

    @Test
    fun `decodeLe32 decodes MT_ASIC_VERSION and checks 7601 upper half`() {
        // 0x76010001 in little-endian: 01 00 01 76
        val bytes = byteArrayOf(0x01, 0x00, 0x01, 0x76)
        val decoded = Mt7601uProtocol.decodeLe32(bytes)
        assertEquals(0x76010001, decoded)
        assertTrue(Mt7601uProtocol.isExpectedMt7601uAsic(decoded))
        assertEquals("0x76010001", Mt7601uProtocol.formatU32Hex(decoded))
    }

    @Test
    fun `isExpectedMt7601uAsic returns false for non-7601 value`() {
        val decoded = Mt7601uProtocol.decodeLe32(byteArrayOf(0x00, 0x00, 0x72, 0x76))
        assertFalse(Mt7601uProtocol.isExpectedMt7601uAsic(decoded))
    }

    @Test
    fun `constants match Linux mt7601u driver values`() {
        assertEquals(0xC0, Mt7601uProtocol.BM_REQUEST_TYPE_VENDOR_IN)
        assertEquals(0x07, Mt7601uProtocol.MT_VEND_MULTI_READ)
        assertEquals(0x0000, Mt7601uProtocol.MT_ASIC_VERSION)
        assertEquals(0x1000, Mt7601uProtocol.MT_MAC_CSR0)
    }
}
