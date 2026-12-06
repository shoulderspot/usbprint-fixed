package com.usbprint.core

import java.io.IOException

/**
 * One USB bulk IN/OUT endpoint pair, as seen by the protocol layer.
 * The Android layer implements this with UsbDeviceConnection.bulkTransfer(); tests implement it with a fake printer.
 */
interface UsbPipe : AutoCloseable {
    /** Writes all [length] bytes or throws. */
    @Throws(IOException::class)
    fun write(data: ByteArray, offset: Int = 0, length: Int = data.size, timeoutMs: Int = 10_000)

    /** Reads up to [length] bytes. Returns the count, 0 on timeout, -1 when the device is gone. */
    @Throws(IOException::class)
    fun read(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int
}
