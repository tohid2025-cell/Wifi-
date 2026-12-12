package com.example

import com.example.usb.FirmwareLoaderKnownGood
import com.example.usb.RunAllState
import com.example.usb.StepRunStatus
import com.example.usb.UsbSwitcherUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class RunAllStateTest {

    @Test
    fun `initial RunAllState has 13 pending steps and known-good firmware defaults`() {
        val state = UsbSwitcherUiState()
        val runAll = state.runAllState

        assertFalse(runAll.isRunning)
        assertNull(runAll.currentStep)
        assertEquals(13, runAll.stepStatuses.size)
        assertEquals(List(13) { StepRunStatus.PENDING }, runAll.stepStatuses)
        assertFalse(runAll.completed)
        assertFalse(runAll.allPassed)
        assertNull(runAll.failedStep)
        assertNull(runAll.macAddress)
        assertNull(runAll.bbpR0Byte)
        assertNull(runAll.bbpRegsWritten)
        assertNull(runAll.rfRegsWritten)
        assertNull(runAll.rfFreqOff)
        assertNull(runAll.calItemsDone)
        assertNull(runAll.calTemp)
        assertNull(runAll.rxdcCallsRan)
        assertNull(runAll.rxdcPollsE)
        assertNull(runAll.rxdcPollsK)
        assertNull(runAll.passiveScanNetworksFound)
        assertNull(runAll.passiveScanFramesTotal)
        assertNull(runAll.activeScanRespondersFound)
        assertNull(runAll.activeScanProbesSent)
        assertNull(runAll.activeScanResponsesReceived)

        assertEquals(true, FirmwareLoaderKnownGood.DEFAULT_SKIP_VENDOR_RESET)
        assertEquals(4096, FirmwareLoaderKnownGood.DEFAULT_CHUNK_PAYLOAD_BYTES)
        assertEquals(false, FirmwareLoaderKnownGood.DEFAULT_USE_USB_REQUEST_URB)
        assertEquals(true, state.firmwareState.skipVendorReset)
        assertEquals(4096, state.firmwareState.chunkPayloadBytes)
    }

    @Test
    fun `RunAllState failure leaves remaining steps skipped and holds 5-line summary`() {
        val statuses = listOf(
            StepRunStatus.PASS,
            StepRunStatus.PASS,
            StepRunStatus.FAIL,
            StepRunStatus.SKIPPED,
            StepRunStatus.SKIPPED,
            StepRunStatus.SKIPPED,
            StepRunStatus.SKIPPED,
            StepRunStatus.SKIPPED,
            StepRunStatus.SKIPPED,
            StepRunStatus.SKIPPED,
            StepRunStatus.SKIPPED,
            StepRunStatus.SKIPPED,
            StepRunStatus.SKIPPED,
        )
        val state = RunAllState(
            isRunning = false,
            currentStep = 3,
            stepStatuses = statuses,
            failedStep = 3,
            failedStepName = "Upload Firmware (mt7601u.bin)",
            failedSummary5Lines = "=== STEP 3 SUMMARY: FAIL ===\nl2\nl3\nl4\nError: FW_DOWNLOAD_FAILED",
            completed = true,
            allPassed = false,
        )

        assertEquals(13, state.stepStatuses.size)
        assertEquals(StepRunStatus.PASS, state.stepStatuses[0])
        assertEquals(StepRunStatus.PASS, state.stepStatuses[1])
        assertEquals(StepRunStatus.FAIL, state.stepStatuses[2])
        assertEquals(StepRunStatus.SKIPPED, state.stepStatuses[3])
        assertEquals(StepRunStatus.SKIPPED, state.stepStatuses[12])
        assertEquals(3, state.failedStep)
    }

    @Test
    fun `RunAllState completed with 13 steps tracks RXDC, passive scan, and active scan stats`() {
        val state = RunAllState(
            isRunning = false,
            currentStep = null,
            stepStatuses = List(13) { StepRunStatus.PASS },
            completed = true,
            allPassed = true,
            macAddress = "00:11:22:33:44:55",
            bbpR0Byte = 0x76,
            rxdcCallsRan = 2,
            rxdcPollsE = 4,
            rxdcPollsK = 3,
            passiveScanNetworksFound = 5,
            passiveScanFramesTotal = 18,
            activeScanRespondersFound = 4,
            activeScanProbesSent = 3,
            activeScanResponsesReceived = 7,
        )

        assertEquals(13, state.stepStatuses.size)
        assertEquals(2, state.rxdcCallsRan)
        assertEquals(4, state.rxdcPollsE)
        assertEquals(3, state.rxdcPollsK)
        assertEquals(5, state.passiveScanNetworksFound)
        assertEquals(18, state.passiveScanFramesTotal)
        assertEquals(4, state.activeScanRespondersFound)
        assertEquals(3, state.activeScanProbesSent)
        assertEquals(7, state.activeScanResponsesReceived)
    }
}
