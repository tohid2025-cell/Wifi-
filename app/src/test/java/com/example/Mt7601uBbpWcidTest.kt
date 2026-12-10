package com.example

import com.example.usb.Mt7601uBbpWcidInitializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Mt7601uBbpWcidTest {

    @Test
    fun bbpCsrReadRequestAndBusyHelpersMatchLinuxPhy() {
        val reqR0 = Mt7601uBbpWcidInitializer.buildBbpReadRequestValue(0)
        // BIT(31) | BIT(19) | BIT(16) | (0 << 8) == 0x80090000
        assertEquals(0x80090000L.toInt(), reqR0)
        assertTrue(Mt7601uBbpWcidInitializer.isBbpBusy(reqR0))

        val reqR12 = Mt7601uBbpWcidInitializer.buildBbpReadRequestValue(0x12)
        assertEquals(0x80091200L.toInt(), reqR12)

        val doneCsr = 0x00090076
        assertFalse(Mt7601uBbpWcidInitializer.isBbpBusy(doneCsr))
        assertEquals(0x76, Mt7601uBbpWcidInitializer.extractBbpReadValue(doneCsr))
    }

    @Test
    fun bbpVersionReadyChecksNonZeroAndNonFf() {
        assertFalse(Mt7601uBbpWcidInitializer.isBbpVersionReady(0x00))
        assertFalse(Mt7601uBbpWcidInitializer.isBbpVersionReady(0xFF))
        assertTrue(Mt7601uBbpWcidInitializer.isBbpVersionReady(0x05))
        assertTrue(Mt7601uBbpWcidInitializer.isBbpVersionReady(0x76))
    }

    @Test
    fun wcidKeyAndAttrMemoryTablesMatchLinuxInit() {
        val wcidWrites = Mt7601uBbpWcidInitializer.buildWcidMemWrites()
        assertEquals(256, wcidWrites.size)
        assertEquals(0x1800, wcidWrites.first().offset)
        assertEquals(-1, wcidWrites.first().value)
        assertEquals(0x1804, wcidWrites[1].offset)
        assertEquals(0x00FFFFFF, wcidWrites[1].value)
        assertEquals(0x1BFC, wcidWrites.last().offset)
        assertEquals(0x00FFFFFF, wcidWrites.last().value)

        val keyWrites = Mt7601uBbpWcidInitializer.buildKeyMemWrites()
        assertEquals(4, keyWrites.size)
        assertEquals(0xB000, keyWrites.first().offset)
        assertEquals(0xB00C, keyWrites.last().offset)
        assertTrue(keyWrites.all { it.value == 0x00000000 })

        val attrWrites = Mt7601uBbpWcidInitializer.buildWcidAttrMemWrites()
        assertEquals(256, attrWrites.size)
        assertEquals(0xA800, attrWrites.first().offset)
        assertEquals(0xABFC, attrWrites.last().offset)
        assertTrue(attrWrites.all { it.value == 0x00000001 })
    }

    @Test
    fun counterRegistersCoverRxAndTxStaCnt0To2() {
        val expectedOffsets = listOf(0x1700, 0x1704, 0x1708, 0x170C, 0x1710, 0x1714)
        assertEquals(expectedOffsets, Mt7601uBbpWcidInitializer.COUNTER_REGISTERS.map { it.second })
    }
}
