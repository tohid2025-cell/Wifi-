package com.example.usb

/**
 * Reference constants and register decoders from the Linux kernel driver:
 * drivers/net/wireless/mediatek/mt7601u/{usb.h, usb.c, regs.h, init.c}
 */
object Mt7601uProtocol {

    const val VENDOR_INTERFACE_CLASS = 0xFF // USB_CLASS_VENDOR_SPEC
    const val EXPECTED_ENDPOINT_COUNT = 8

    // enum mt_vendor_req (drivers/net/wireless/mediatek/mt7601u/usb.h)
    const val MT_VEND_DEV_MODE = 0x01
    const val MT_VEND_WRITE = 0x02
    const val MT_VEND_POWER_ON = 0x04
    const val MT_VEND_MULTI_WRITE = 0x06
    const val MT_VEND_MULTI_READ = 0x07
    const val MT_VEND_READ_EEPROM = 0x09
    const val MT_VEND_WRITE_FCE = 0x42
    const val MT_VEND_WRITE_CFG = 0x46
    const val MT_VEND_READ_CFG = 0x47

    // USB control request type: USB_DIR_IN (0x80) | USB_TYPE_VENDOR (0x40) | USB_RECIP_DEVICE (0x00)
    const val BM_REQUEST_TYPE_VENDOR_IN = 0xC0

    // Register offsets (drivers/net/wireless/mediatek/mt7601u/regs.h)
    const val MT_ASIC_VERSION = 0x0000
    const val MT_MAC_CSR0 = 0x1000

    // mt7601u_vendor_request parameters
    const val MT_VEND_BUF_SIZE = 4 // sizeof(__le32)
    const val MT_VEND_REQ_MAX_RETRY = 10
    const val MT_VEND_REQ_TOUT_MS = 500 // Kernel uses 300ms; 500ms gives Android USB Host safe margin

    fun decodeLe32(bytes: ByteArray): Int {
        require(bytes.size >= MT_VEND_BUF_SIZE) {
            "Expected at least $MT_VEND_BUF_SIZE bytes, got ${bytes.size}"
        }
        return (bytes[0].toInt() and 0xFF) or
            ((bytes[1].toInt() and 0xFF) shl 8) or
            ((bytes[2].toInt() and 0xFF) shl 16) or
            ((bytes[3].toInt() and 0xFF) shl 24)
    }

    fun formatU32Hex(value: Int): String = "0x%08X".format(value)

    fun isExpectedMt7601uAsic(asicVersion: Int): Boolean =
        ((asicVersion ushr 16) and 0xFFFF) == 0x7601
}

data class Mt7601uRegisterRead(
    val registerName: String,
    val offset: Int,
    val bytesReturned: Int,
    val rawBytes: ByteArray?,
    val decodedValue: Int?,
    val error: String? = null,
) {
    fun valueHex(): String = decodedValue?.let { Mt7601uProtocol.formatU32Hex(it) } ?: "N/A"
    fun rawHex(): String = rawBytes?.let { ScsiBotProtocol.formatHex(it) } ?: "N/A"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Mt7601uRegisterRead) return false
        return registerName == other.registerName &&
            offset == other.offset &&
            bytesReturned == other.bytesReturned &&
            rawBytes.contentEquals(other.rawBytes) &&
            decodedValue == other.decodedValue &&
            error == other.error
    }

    override fun hashCode(): Int {
        var result = registerName.hashCode()
        result = 31 * result + offset
        result = 31 * result + bytesReturned
        result = 31 * result + (rawBytes?.contentHashCode() ?: 0)
        result = 31 * result + (decodedValue ?: 0)
        result = 31 * result + (error?.hashCode() ?: 0)
        return result
    }
}

data class Mt7601uProbeResult(
    val interfaceClass: Int,
    val interfaceSubclass: Int,
    val interfaceProtocol: Int,
    val endpoints: List<UsbEndpointSummary>,
    val asicRead: Mt7601uRegisterRead,
    val macRead: Mt7601uRegisterRead,
) {
    val isMt7601uAsicMatch: Boolean
        get() = asicRead.decodedValue?.let { Mt7601uProtocol.isExpectedMt7601uAsic(it) } == true
}
