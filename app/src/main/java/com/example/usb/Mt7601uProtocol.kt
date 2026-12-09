package com.example.usb

/**
 * Reference constants, firmware header parser, and DMA packet builders from the Linux kernel driver:
 * drivers/net/wireless/mediatek/mt7601u/{usb.h, usb.c, regs.h, dma.h, mcu.h, mcu.c}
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

    // MT_VEND_DEV_MODE wValue constants (usb.h / mcu.c)
    const val MT_VEND_DEV_MODE_RESET = 0x0001
    const val MT_VEND_DEV_MODE_IVB = 0x0012

    // USB bmRequestType values (direction | USB_TYPE_VENDOR (0x40) | USB_RECIP_DEVICE (0x00))
    const val BM_REQUEST_TYPE_VENDOR_IN = 0xC0
    const val BM_REQUEST_TYPE_VENDOR_OUT = 0x40

    // Register offsets (drivers/net/wireless/mediatek/mt7601u/regs.h & mcu.c)
    const val MT_ASIC_VERSION = 0x0000
    const val MT_FCE_DMA_ADDR = 0x0230
    const val MT_FCE_DMA_LEN = 0x0234
    const val MT_USB_DMA_CFG = 0x0238
    const val MT_PBF_CFG = 0x0404
    const val MT_MCU_COM_REG0 = 0x0730
    const val MT_MCU_COM_REG1 = 0x0734
    const val MT_FCE_PSE_CTRL = 0x0800
    const val MT_TX_CPU_FROM_FCE_CPU_DESC_IDX = 0x09A8
    const val MT_MAC_CSR0 = 0x1000

    // Unnamed magic register writes in mcu.c mt7601u_load_firmware() (copied verbatim from Linux driver)
    const val MT_MCU_INIT_REG_094C = 0x094C
    const val MT_MCU_INIT_REG_0A44 = 0x0A44
    const val MT_MCU_INIT_REG_0230_VAL = 0x00084210 // written to 0x0230 right after reset
    const val MT_MCU_INIT_REG_0400 = 0x0400
    const val MT_MCU_INIT_REG_0400_VAL = 0x00080C00

    // MT_PBF_CFG TX queue enable bits (regs.h)
    const val MT_PBF_CFG_TX0Q_EN = 1 shl 0
    const val MT_PBF_CFG_TX1Q_EN = 1 shl 1
    const val MT_PBF_CFG_TX2Q_EN = 1 shl 2
    const val MT_PBF_CFG_TX3Q_EN = 1 shl 3
    const val MT_PBF_CFG_TXQ_EN_MASK =
        MT_PBF_CFG_TX0Q_EN or MT_PBF_CFG_TX1Q_EN or MT_PBF_CFG_TX2Q_EN or MT_PBF_CFG_TX3Q_EN

    // MT_USB_DMA_CFG bit flags (regs.h)
    const val MT_USB_DMA_CFG_TX_CLR = 1 shl 19      // BIT(19) = 0x00080000
    const val MT_USB_DMA_CFG_RX_BULK_EN = 1 shl 22  // BIT(22) = 0x00400000
    const val MT_USB_DMA_CFG_TX_BULK_EN = 1 shl 23  // BIT(23) = 0x00800000

    // MT_MCU_COM_REG1 handshake bit (mcu.c)
    const val MT_MCU_COM_REG1_FW_READY_BIT = 1 shl 31 // BIT(31) = 0x80000000

    // Firmware layout & DMA transfer constants (mcu.h / mcu.c / dma.h)
    const val MT_FW_HEADER_SIZE = 32
    const val MT_MCU_IVB_SIZE = 0x40 // 64 bytes
    const val MT_MCU_DLM_OFFSET = 0x80000
    const val MCU_FW_URB_MAX_PAYLOAD = 0x3800 // 14,336 bytes
    const val MT_DMA_HDR_LEN = 4

    // NOTE: In dma.h, enum dma_msg_port orders:
    // WLAN_PORT=0, CPU_RX_PORT=1, CPU_TX_PORT=2, HOST_PORT=3, VIRTUAL_CPU_RX_PORT=4, VIRTUAL_CPU_TX_PORT=5.
    // Some Ralink/mt7601u references list CPU_TX_PORT=5; verify against live chip response if upload stalls.
    const val CPU_TX_PORT = 2

    // NOTE: In dma.h, enum mt76_info_type orders DMA_PACKET=0, DMA_COMMAND=1.
    const val DMA_PACKET = 0

    // mt7601u_vendor_request parameters
    const val MT_VEND_BUF_SIZE = 4 // sizeof(__le32)
    const val MT_VEND_REQ_MAX_RETRY = 10
    const val MT_VEND_REQ_TOUT_MS = 500
    const val MCU_POLL_TIMEOUT_MS = 500L
    const val FIRMWARE_RUNNING_POLL_ATTEMPTS = 100
    const val FIRMWARE_RUNNING_POLL_INTERVAL_MS = 10L

    fun decodeLe32(bytes: ByteArray, offset: Int = 0): Int {
        require(bytes.size >= offset + 4) {
            "Expected at least ${offset + 4} bytes, got ${bytes.size}"
        }
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    }

    fun decodeLe16(bytes: ByteArray, offset: Int = 0): Int {
        require(bytes.size >= offset + 2) {
            "Expected at least ${offset + 2} bytes, got ${bytes.size}"
        }
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    fun writeLe32(dest: ByteArray, offset: Int, value: Int) {
        dest[offset] = (value and 0xFF).toByte()
        dest[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dest[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dest[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    fun formatU32Hex(value: Int): String = "0x%08X".format(value)

    fun isExpectedMt7601uAsic(asicVersion: Int): Boolean =
        ((asicVersion ushr 16) and 0xFFFF) == 0x7601

    /**
     * Constructs the 32-bit TXD descriptor info word for __mt7601u_dma_fw:
     *   MT_TXD_INFO_TYPE  = GENMASK(31, 30) -> DMA_PACKET (0)
     *   MT_TXD_INFO_DPORT = GENMASK(29, 27) -> CPU_TX_PORT (2)
     *   MT_TXD_INFO_LEN   = GENMASK(15, 0)  -> len
     */
    fun buildDmaTxDescriptor(
        len: Int,
        dPort: Int = CPU_TX_PORT,
        infoType: Int = DMA_PACKET,
    ): Int {
        return ((infoType and 0x03) shl 30) or
            ((dPort and 0x07) shl 27) or
            (len and 0xFFFF)
    }

    /**
     * Builds the USB bulk-OUT buffer matching __mt7601u_dma_fw:
     *   [4-byte LE TXD header] + [chunk data (len)] + [zero pad]
     *   total length = MT_DMA_HDR_LEN (4) + roundup(len, 4) + 4
     */
    fun buildDmaFwChunkPacket(chunk: ByteArray): ByteArray {
        val len = chunk.size
        val lenAligned = roundUp4(len)
        val totalLen = MT_DMA_HDR_LEN + lenAligned + 4
        val packet = ByteArray(totalLen)
        val txd = buildDmaTxDescriptor(len)
        writeLe32(packet, 0, txd)
        chunk.copyInto(packet, destinationOffset = MT_DMA_HDR_LEN)
        return packet
    }

    fun roundUp4(value: Int): Int = (value + 3) and 3.inv()

    fun looksLikeHtmlError(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val prefixLen = minOf(bytes.size, 256)
        val head = bytes.copyOfRange(0, prefixLen)
            .toString(Charsets.UTF_8)
            .trimStart()
            .lowercase()
        return head.startsWith("<!doctype") ||
            head.startsWith("<html") ||
            head.startsWith("<head") ||
            head.startsWith("<body") ||
            head.startsWith("<?xml")
    }

    fun parseFirmwareImage(bytes: ByteArray): Result<Mt7601uFirmwareImage> {
        if (bytes.isEmpty()) {
            return Result.failure(IllegalArgumentException("Firmware file is empty (0 bytes)"))
        }
        if (looksLikeHtmlError(bytes)) {
            return Result.failure(
                IllegalArgumentException("File looks like HTML/XML error content, not mt7601u.bin"),
            )
        }
        if (bytes.size < MT_FW_HEADER_SIZE + MT_MCU_IVB_SIZE) {
            return Result.failure(
                IllegalArgumentException(
                    "File too small (${bytes.size} bytes) for 32B header + 64B IVB",
                ),
            )
        }

        val ilmLen = decodeLe32(bytes, 0)
        val dlmLen = decodeLe32(bytes, 4)
        val buildVer = decodeLe16(bytes, 8)
        val fwVer = decodeLe16(bytes, 10)
        val buildTimeBytes = bytes.copyOfRange(16, 32)
        val buildTime = buildTimeBytes
            .takeWhile { it != 0.toByte() }
            .toByteArray()
            .toString(Charsets.US_ASCII)
            .trim()

        if (ilmLen < MT_MCU_IVB_SIZE || dlmLen < 0) {
            return Result.failure(
                IllegalArgumentException("Invalid firmware header lengths: ilmLen=$ilmLen, dlmLen=$dlmLen"),
            )
        }

        val expectedTotal = MT_FW_HEADER_SIZE.toLong() + ilmLen.toLong() + dlmLen.toLong()
        if (expectedTotal != bytes.size.toLong()) {
            return Result.failure(
                IllegalArgumentException(
                    "Size mismatch: header expects $expectedTotal bytes (32 + $ilmLen ILM + $dlmLen DLM), file is ${bytes.size} bytes",
                ),
            )
        }

        val ivbStart = MT_FW_HEADER_SIZE
        val ivbEnd = ivbStart + MT_MCU_IVB_SIZE
        val ilmEnd = MT_FW_HEADER_SIZE + ilmLen
        val dlmEnd = ilmEnd + dlmLen

        val ivb = bytes.copyOfRange(ivbStart, ivbEnd)
        val ilmBody = bytes.copyOfRange(ivbEnd, ilmEnd)
        val dlmBody = bytes.copyOfRange(ilmEnd, dlmEnd)

        return Result.success(
            Mt7601uFirmwareImage(
                totalSize = bytes.size,
                firstBytesHex = ScsiBotProtocol.formatHex(bytes.copyOfRange(0, minOf(bytes.size, 32))),
                ilmLen = ilmLen,
                dlmLen = dlmLen,
                buildVer = buildVer,
                fwVer = fwVer,
                buildTime = buildTime,
                ivb = ivb,
                ilmBody = ilmBody,
                dlmBody = dlmBody,
            ),
        )
    }
}

data class Mt7601uFirmwareImage(
    val totalSize: Int,
    val firstBytesHex: String,
    val ilmLen: Int,
    val dlmLen: Int,
    val buildVer: Int,
    val fwVer: Int,
    val buildTime: String,
    val ivb: ByteArray,
    val ilmBody: ByteArray,
    val dlmBody: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Mt7601uFirmwareImage) return false
        return totalSize == other.totalSize &&
            ilmLen == other.ilmLen &&
            dlmLen == other.dlmLen &&
            buildVer == other.buildVer &&
            fwVer == other.fwVer &&
            buildTime == other.buildTime &&
            ivb.contentEquals(other.ivb) &&
            ilmBody.contentEquals(other.ilmBody) &&
            dlmBody.contentEquals(other.dlmBody)
    }

    override fun hashCode(): Int {
        var result = totalSize
        result = 31 * result + ilmLen
        result = 31 * result + dlmLen
        result = 31 * result + buildVer
        result = 31 * result + fwVer
        result = 31 * result + buildTime.hashCode()
        result = 31 * result + ivb.contentHashCode()
        result = 31 * result + ilmBody.contentHashCode()
        result = 31 * result + dlmBody.contentHashCode()
        return result
    }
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
