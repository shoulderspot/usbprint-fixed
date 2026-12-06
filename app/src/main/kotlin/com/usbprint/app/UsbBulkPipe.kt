package com.usbprint.app

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import com.usbprint.core.UsbPipe
import java.io.IOException

/**
 * Bulk IN/OUT endpoints of one claimed USB interface.
 * Reads go through a staging buffer that is a multiple of the endpoint packet size, because bulkTransfer()
 * fails with "overflow" if asked for fewer bytes than a full packet.
 */
class UsbBulkPipe(
    private val conn: UsbDeviceConnection,
    val iface: UsbInterface,
    private val epIn: UsbEndpoint?,
    private val epOut: UsbEndpoint,
    private val isAttached: () -> Boolean
) : UsbPipe {
    private val stage = ByteArray(16 * 1024)
    private var stagePos = 0
    private var stageLen = 0

    override fun write(data: ByteArray, offset: Int, length: Int, timeoutMs: Int) {
        var pos = 0
        var stalls = 0
        while (pos < length) {
            val n = minOf(WRITE_CHUNK, length - pos)
            val r = conn.bulkTransfer(epOut, data, offset + pos, n, timeoutMs)
            if (r < 0) throw IOException(if (isAttached()) "USB write failed (printer busy or not responding)" else "USB device disconnected")
            if (r == 0 && ++stalls > 20) throw IOException("USB write stalled")
            pos += r
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
        val inEp = epIn ?: throw IOException("This USB interface is write-only")
        if (stagePos >= stageLen) {
            if (!isAttached()) return -1
            val r = conn.bulkTransfer(inEp, stage, 0, stage.size, timeoutMs)
            if (r <= 0) return if (isAttached()) 0 else -1 // bulkTransfer returns -1 for timeouts too
            stagePos = 0; stageLen = r
        }
        val n = minOf(length, stageLen - stagePos)
        System.arraycopy(stage, stagePos, buffer, offset, n)
        stagePos += n
        return n
    }

    /** Releases the interface only; the shared connection is closed by the session. */
    override fun close() { runCatching { conn.releaseInterface(iface) } }

    private companion object { const val WRITE_CHUNK = 16 * 1024 }
}
