package com.indigo.mobileobservatory.camera.toupcam

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import com.indigo.mobileobservatory.util.FileLogger

internal class GsAafHidTransport private constructor(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val input: UsbEndpoint,
    private val output: UsbEndpoint?
) {
    val protocol = GsAafHidProtocol(::send, ::receive)

    fun release() {
        connection.releaseInterface(usbInterface)
    }

    private fun send(report: ByteArray): Boolean {
        val transferred = if (output != null) {
            connection.bulkTransfer(output, report, report.size, GsAafHidProtocol.TIMEOUT_MS)
        } else {
            connection.controlTransfer(
                HID_SET_REPORT_REQUEST_TYPE, HID_SET_REPORT, OUTPUT_REPORT_VALUE, usbInterface.id,
                report, report.size, GsAafHidProtocol.TIMEOUT_MS
            )
        }
        if (transferred != report.size) {
            val register = ((report[2].toInt() and 0xff) shl 8) or (report[3].toInt() and 0xff)
            FileLogger.d(GsAafHidProtocol.TAG, "USB output register=0x${register.toString(16)} bytes=$transferred/${report.size}")
        }
        return transferred == report.size
    }

    private fun receive(report: ByteArray, timeoutMs: Int): Int =
        connection.bulkTransfer(input, report, report.size, timeoutMs)

    companion object {
        private const val HID_SET_REPORT_REQUEST_TYPE = 0x21
        private const val HID_SET_REPORT = 0x09
        private const val OUTPUT_REPORT_VALUE = 0x0200 or GsAafHidProtocol.REPORT_ID

        fun claim(device: UsbDevice, connection: UsbDeviceConnection): GsAafHidTransport? {
            val tag = GsAafHidProtocol.TAG
            val interfaces = (0 until device.interfaceCount).map(device::getInterface)
            val usbInterface = interfaces.singleOrNull { it.interfaceClass == UsbConstants.USB_CLASS_HID }
            if (usbInterface == null) {
                FileLogger.w(tag, "Expected one HID interface deviceId=${device.deviceId} interfaces=${interfaces.map { it.interfaceClass }}")
                return null
            }
            val endpoints = (0 until usbInterface.endpointCount).map(usbInterface::getEndpoint)
            val input = endpoints.singleOrNull { it.isInterruptEndpoint(UsbConstants.USB_DIR_IN) }
            val output = endpoints.singleOrNull { it.isInterruptEndpoint(UsbConstants.USB_DIR_OUT) }
            FileLogger.i(tag, "USB interface=${usbInterface.id} endpoints=${endpoints.map {
                "0x${it.address.toString(16)}/${it.type}/${it.maxPacketSize}"
            }} outputRoute=${if (output == null) "set-report" else "interrupt"}")
            if (input == null || input.maxPacketSize < GsAafHidProtocol.REPORT_LENGTH ||
                (output != null && output.maxPacketSize < GsAafHidProtocol.REPORT_LENGTH)) {
                FileLogger.w(tag, "HID endpoints incompatible with ${GsAafHidProtocol.REPORT_LENGTH}-byte reports")
                return null
            }
            if (!connection.claimInterface(usbInterface, true)) {
                FileLogger.w(tag, "USB claim failed deviceId=${device.deviceId} interface=${usbInterface.id}")
                return null
            }
            return GsAafHidTransport(connection, usbInterface, input, output)
        }

        private fun UsbEndpoint.isInterruptEndpoint(direction: Int): Boolean =
            type == UsbConstants.USB_ENDPOINT_XFER_INT && this.direction == direction
    }
}
