package com.usbprint.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import java.io.IOException

/** Finds printers on the USB host port, asks for permission and opens them. */
class UsbPrinterManager(private val ctx: Context) {
    private val usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager

    /** A printer interface we can talk to. [protocol] 4 = IPP-USB, 2 = bidirectional raw, 1 = one-way raw. */
    class Candidate(val device: UsbDevice, val iface: UsbInterface, val protocol: Int, val ippInterfaces: List<UsbInterface>) {
        val vendorId get() = device.vendorId
        val isXerox get() = device.vendorId == XEROX_VID
        val title: String get() = listOfNotNull(device.manufacturerName, device.productName).joinToString(" ")
            .ifBlank { "USB printer %04x:%04x".format(device.vendorId, device.productId) }
        val protocolLabel get() = when (protocol) { 4 -> "IPP over USB"; 2 -> "Raw USB (two-way)"; 1 -> "Raw USB (one-way)"; else -> "USB printer class" }
    }

    fun findPrinters(): List<Candidate> = usb.deviceList.values.mapNotNull { d ->
        val ifs = (0 until d.interfaceCount).map { d.getInterface(it) }
            .filter { it.interfaceClass == UsbConstants.USB_CLASS_PRINTER && it.interfaceSubclass == 1 }
        if (ifs.isEmpty()) return@mapNotNull null
        val ipp = ifs.filter { it.interfaceProtocol == 4 }
        val best = ipp.firstOrNull() ?: ifs.firstOrNull { it.interfaceProtocol == 2 } ?: ifs.first()
        Candidate(d, best, best.interfaceProtocol, ipp)
    }

    fun hasPermission(c: Candidate) = usb.hasPermission(c.device)

    fun requestPermission(c: Candidate, onResult: (Boolean) -> Unit) {
        if (usb.hasPermission(c.device)) { onResult(true); return }
        val action = "${ctx.packageName}.USB_PERMISSION"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                runCatching { ctx.unregisterReceiver(this) }
                onResult(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
            }
        }
        val filter = IntentFilter(action)
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else ctx.registerReceiver(receiver, filter)
        // The system fills in extras, so the PendingIntent must be mutable on Android 12+, and explicit on Android 14+.
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        usb.requestPermission(c.device, PendingIntent.getBroadcast(ctx, 0, Intent(action).setPackage(ctx.packageName), flags))
    }

    /** Opens the device and claims its printer interface(s). Blocking – call off the main thread. */
    fun open(c: Candidate): PrinterSession {
        val conn = usb.openDevice(c.device) ?: throw IOException("Cannot open the USB device. Is permission granted?")
        val attached = { usb.deviceList.containsKey(c.device.deviceName) }
        val wanted = if (c.protocol == 4) c.ippInterfaces else listOf(c.iface)
        val pipes = ArrayList<UsbBulkPipe>()
        for (i in wanted) {
            var epIn: android.hardware.usb.UsbEndpoint? = null
            var epOut: android.hardware.usb.UsbEndpoint? = null
            for (e in 0 until i.endpointCount) {
                val ep = i.getEndpoint(e)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_IN) epIn = epIn ?: ep else epOut = epOut ?: ep
            }
            if (epOut == null || (c.protocol == 4 && epIn == null)) continue
            if (!conn.claimInterface(i, true)) continue
            conn.setInterface(i) // selects the alternate setting that carries this protocol
            pipes += UsbBulkPipe(conn, i, epIn, epOut, attached)
        }
        if (pipes.isEmpty()) { conn.close(); throw IOException("Could not claim the printer interface. Another app may be using the printer.") }
        Thread.sleep(150) // IPP-USB: let the device start its HTTP server on the new alternate setting
        return PrinterSession(c, conn, pipes)
    }

    companion object { const val XEROX_VID = 0x0924 }
}
