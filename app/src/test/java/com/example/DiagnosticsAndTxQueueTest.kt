package com.example

import com.example.usb.DiagnosisSeverity
import com.example.usb.DiagnosticsAnalyzer
import com.example.usb.DiagnosticsDnsResult
import com.example.usb.DiagnosticsPingLine
import com.example.usb.DiagnosticsUiState
import com.example.usb.Mt7601uSessionSnapshot
import com.example.usb.Mt7601uVpnPackets
import com.example.usb.Mt7601uVpnSnapshot
import com.example.usb.PingTargetStatus
import com.example.usb.SessionConnectionState
import com.example.usb.SpeedDebugController
import com.example.usb.SpeedDebugTelemetry
import com.example.usb.VpnBridgeState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DiagnosticsAndTxQueueTest {

    @Before
    fun setUp() {
        SpeedDebugController.resetCounters()
    }

    @After
    fun tearDown() {
        SpeedDebugController.resetCounters()
    }

    private fun buildIpv4TcpPacket(totalLen: Int, tcpFlags: Int): ByteArray {
        val pkt = ByteArray(totalLen)
        pkt[0] = 0x45 // IPv4, IHL=20
        pkt[2] = ((totalLen ushr 8) and 0xFF).toByte()
        pkt[3] = (totalLen and 0xFF).toByte()
        pkt[9] = 6 // TCP
        pkt[20 + 12] = 0x50 // TCP data offset = 20 bytes
        pkt[20 + 13] = tcpFlags.toByte()
        return pkt
    }

    private fun buildIpv4UdpPacket(totalLen: Int, srcPort: Int, dstPort: Int): ByteArray {
        val pkt = ByteArray(totalLen)
        pkt[0] = 0x45
        pkt[2] = ((totalLen ushr 8) and 0xFF).toByte()
        pkt[3] = (totalLen and 0xFF).toByte()
        pkt[9] = 17 // UDP
        pkt[20] = ((srcPort ushr 8) and 0xFF).toByte()
        pkt[21] = (srcPort and 0xFF).toByte()
        pkt[22] = ((dstPort ushr 8) and 0xFF).toByte()
        pkt[23] = (dstPort and 0xFF).toByte()
        return pkt
    }

    private fun buildIpv4IcmpPacket(): ByteArray {
        val pkt = ByteArray(48)
        pkt[0] = 0x45
        pkt[2] = 0
        pkt[3] = 48
        pkt[9] = 1 // ICMP
        return pkt
    }

    @Test
    fun classifyIpv4AndMpduPriority_distinguishesTcpAckSmallControlAndBulkData() {
        val pureTcpAck = buildIpv4TcpPacket(totalLen = 40, tcpFlags = 0x10)
        val bulkTcpData = buildIpv4TcpPacket(totalLen = 1400, tcpFlags = 0x18)
        val dnsQuery = buildIpv4UdpPacket(totalLen = 72, srcPort = 45000, dstPort = 53)
        val icmpEcho = buildIpv4IcmpPacket()
        val largeUdp = buildIpv4UdpPacket(totalLen = 900, srcPort = 5000, dstPort = 5001)

        assertEquals(Mt7601uVpnPackets.TxPacketPriority.TCP_ACK, Mt7601uVpnPackets.classifyIpv4PacketPriority(pureTcpAck))
        assertEquals(Mt7601uVpnPackets.TxPacketPriority.NORMAL, Mt7601uVpnPackets.classifyIpv4PacketPriority(bulkTcpData))
        assertEquals(Mt7601uVpnPackets.TxPacketPriority.SMALL_CONTROL, Mt7601uVpnPackets.classifyIpv4PacketPriority(dnsQuery))
        assertEquals(Mt7601uVpnPackets.TxPacketPriority.SMALL_CONTROL, Mt7601uVpnPackets.classifyIpv4PacketPriority(icmpEcho))
        assertEquals(Mt7601uVpnPackets.TxPacketPriority.NORMAL, Mt7601uVpnPackets.classifyIpv4PacketPriority(largeUdp))

        val bssid = ByteArray(6) { 0x11 }
        val sta = ByteArray(6) { 0x22 }
        val dst = ByteArray(6) { 0x33 }
        val ackMpdu = Mt7601uVpnPackets.buildProtectedIpv4DataMpdu(bssid, sta, dst, pureTcpAck)
        val dataMpdu = Mt7601uVpnPackets.buildProtectedIpv4DataMpdu(bssid, sta, dst, bulkTcpData)

        assertEquals(Mt7601uVpnPackets.TxPacketPriority.TCP_ACK, Mt7601uVpnPackets.classifyProtectedMpduPriority(ackMpdu))
        assertEquals(Mt7601uVpnPackets.TxPacketPriority.NORMAL, Mt7601uVpnPackets.classifyProtectedMpduPriority(dataMpdu))
    }

    @Test
    fun prioritizedTxQueue_capacity512_prioritizesTcpAckAndDropsOldestLargeOnOverflow() {
        val evictedItems = mutableListOf<String>()
        val queue = Mt7601uVpnPackets.PrioritizedTxQueue<String>(
            capacity = 512,
            onEvict = { evictedItems += it },
        )
        assertEquals(512, queue.capacity)

        // Fill queue completely with 512 large NORMAL packets
        for (i in 0 until 512) {
            val out = queue.offer("bulk-$i", Mt7601uVpnPackets.TxPacketPriority.NORMAL)
            assertTrue(out.accepted)
            assertFalse(out.evictedOldest)
        }
        assertEquals(512, queue.size())

        // Incoming SMALL_CONTROL and TCP_ACK must evict oldest NORMAL packets and NEVER be dropped
        val smallOut = queue.offer("dns-0", Mt7601uVpnPackets.TxPacketPriority.SMALL_CONTROL)
        assertTrue(smallOut.accepted)
        assertTrue(smallOut.evictedOldest)
        assertEquals(512, queue.size())

        val ackOut1 = queue.offer("ack-1", Mt7601uVpnPackets.TxPacketPriority.TCP_ACK)
        val ackOut2 = queue.offer("ack-2", Mt7601uVpnPackets.TxPacketPriority.TCP_ACK)
        assertTrue(ackOut1.accepted && ackOut1.evictedOldest)
        assertTrue(ackOut2.accepted && ackOut2.evictedOldest)
        assertEquals(listOf("bulk-0", "bulk-1", "bulk-2"), evictedItems)

        // Draining order must yield TCP_ACK first, then SMALL_CONTROL, then remaining NORMAL starting at bulk-3
        assertEquals("ack-1", queue.pollImmediate())
        assertEquals("ack-2", queue.pollImmediate())
        assertEquals("dns-0", queue.pollImmediate())
        assertEquals("bulk-3", queue.pollImmediate())
    }

    @Test
    fun speedDebugController_recordsLatenciesQueueDepthDropsAndAuthFailure() {
        SpeedDebugController.recordTxQueueFullDrops(7)
        SpeedDebugController.recordQueueDepth(12)
        SpeedDebugController.recordQueueDepth(48)
        SpeedDebugController.recordUsbReadLatencyNs(1_500_000L)
        SpeedDebugController.recordUsbWriteLatencyNs(2_500_000L)
        SpeedDebugController.recordPacketProcessingLatencyNs(500_000L)
        SpeedDebugController.recordVpnTunLatencyNs(3_000_000L)
        SpeedDebugController.reportDeauthOrHandshakeFailure("M3_MIC: fail")

        val snap = SpeedDebugController.tickMbpsWindow(nowMs = 2_000L)
        assertEquals(7L, snap.txQueueFullDrops)
        assertEquals(7L, snap.drops)
        assertEquals(30.0, snap.queueDepthAvg, 0.01)
        assertEquals(48, snap.queueDepthMax)
        assertEquals(1.5, snap.usbReadAvgMs, 0.05)
        assertEquals(2.5, snap.usbWriteMaxMs, 0.05)
        assertEquals(0.5, snap.packetProcAvgMs, 0.05)
        assertEquals(3.0, snap.vpnTunAvgMs, 0.05)
        assertTrue(snap.deauthOrHandshakeFailed)
        assertEquals("M3_MIC: fail", snap.lastAuthFailureDetail)
    }

    @Test
    fun diagnosticsAnalyzer_evaluatesAllRulesAndFormatsCopyReport() {
        val diag = DiagnosticsUiState(
            running = false,
            phase = "Completed",
            downloadMbps = 12.4,
            uploadMbps = 3.1,
            routerPing = DiagnosticsPingLine("Router", "192.168.1.1", sent = 5, received = 5, lossPercent = 0.0, minMs = 8.0, avgMs = 15.0, maxMs = 24.0, status = PingTargetStatus.PASS),
            cloudflarePing = DiagnosticsPingLine("Cloudflare DNS", "1.1.1.1", sent = 5, received = 5, lossPercent = 0.0, minMs = 20.0, avgMs = 25.0, maxMs = 30.0, status = PingTargetStatus.PASS),
            googlePing = DiagnosticsPingLine("Google DNS", "8.8.8.8", sent = 5, received = 0, lossPercent = 100.0, status = PingTargetStatus.FAIL),
            dnsResult = DiagnosticsDnsResult(status = PingTargetStatus.FAIL, detail = "timeout"),
        )
        val session = Mt7601uSessionSnapshot(
            state = SessionConnectionState.CONNECTED,
            ssid = "OfficeWifi",
            apRssiDbm = -58,
            currentTxRateMbps = 54,
            uptimeSec = 42L,
        )
        val vpn = Mt7601uVpnSnapshot(
            state = VpnBridgeState.ACTIVE,
            txDropQueueFull = 5L,
            txErrors = 1L,
            uptimeSec = 40L,
        )
        val telemetry = SpeedDebugTelemetry(
            txRetries = 9L,
            rxErrors = 2L,
            drops = 6L,
            txQueueFullDrops = 5L,
            queueDepthAvg = 14.5,
            queueDepthMax = 64,
            usbReadAvgMs = 1.2,
            usbReadMaxMs = 4.0,
            usbWriteAvgMs = 2.1,
            usbWriteMaxMs = 8.0,
            packetProcAvgMs = 6.5,
            packetProcMaxMs = 18.0,
            vpnTunAvgMs = 1.1,
            vpnTunMaxMs = 3.5,
            deauthOrHandshakeFailed = true,
            lastAuthFailureDetail = "AUTH: status=15",
            activePhyLabel = "OFDM",
            activeRateMbps = 54,
        )

        val issues = DiagnosticsAnalyzer.analyze(diag, session, vpn, telemetry)
        val ids = issues.map { it.id }
        assertTrue(ids.contains("auth_or_deauth"))
        assertTrue(ids.contains("usb_errors"))
        assertTrue(ids.contains("router_no_internet"))
        assertTrue(ids.contains("tx_queue_full"))
        assertTrue(ids.contains("dns_problem"))
        assertTrue(ids.contains("weak_wifi"))
        assertTrue(ids.contains("phone_processing_slow"))
        assertTrue(ids.contains("legacy_54m"))
        assertEquals(1, issues.count { it.isBiggestBottleneck })
        assertEquals("auth_or_deauth", issues.first { it.isBiggestBottleneck }.id)

        val report = DiagnosticsAnalyzer.formatCopyReport(diag, session, vpn, telemetry, issues)
        assertTrue(report.contains("12.40 Mbps"))
        assertTrue(report.contains("3.10 Mbps"))
        assertTrue(report.contains("TX queueFull drops=5"))
        assertTrue(report.contains("[BIGGEST BOTTLENECK]"))
        assertTrue(report.contains("Wrong password or router rejected the connection."))
        assertTrue(report.contains("Sending to the dongle is too slow, packets are being dropped."))

        // Healthy case
        val healthyDiag = DiagnosticsUiState(
            routerPing = DiagnosticsPingLine("Router", "192.168.1.1", sent = 5, received = 5, lossPercent = 0.0, minMs = 2.0, avgMs = 3.5, maxMs = 5.0, status = PingTargetStatus.PASS),
            cloudflarePing = DiagnosticsPingLine("Cloudflare DNS", "1.1.1.1", sent = 5, received = 5, lossPercent = 0.0, minMs = 12.0, avgMs = 15.0, maxMs = 19.0, status = PingTargetStatus.PASS),
            googlePing = DiagnosticsPingLine("Google DNS", "8.8.8.8", sent = 5, received = 5, lossPercent = 0.0, minMs = 14.0, avgMs = 16.0, maxMs = 21.0, status = PingTargetStatus.PASS),
            dnsResult = DiagnosticsDnsResult(status = PingTargetStatus.PASS, detail = "resolved"),
        )
        val healthyIssues = DiagnosticsAnalyzer.analyze(
            healthyDiag,
            session.copy(currentTxRateMbps = 65),
            Mt7601uVpnSnapshot(state = VpnBridgeState.ACTIVE),
            SpeedDebugTelemetry(activePhyLabel = "HT MCS 7 (20MHz)", activeRateMbps = 65),
        )
        assertEquals(1, healthyIssues.size)
        assertEquals(DiagnosisSeverity.OK, healthyIssues.first().severity)
        assertFalse(healthyIssues.first().isBiggestBottleneck)
    }
}
