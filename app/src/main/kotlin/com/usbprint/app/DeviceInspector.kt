package com.usbprint.app

import android.content.Context
import android.hardware.usb.UsbManager

/** Plain-text dump of every USB device and interface – paste this when a printer is not recognised. */
object DeviceInspector {
    fun dump(ctx: Context): String {
        val usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        val devices = usb.deviceList.values
        if (devices.isEmpty()) return "No USB devices are visible.\nCheck: OTG adapter, cable, and that the phone supports USB host mode."
        val sb = StringBuilder()
        for (d in devices) {
            sb.append("Device ${d.deviceName}\n  vendor=0x%04x product=0x%04x class=%d subclass=%d protocol=%d\n".format(d.vendorId, d.productId, d.deviceClass, d.deviceSubclass, d.deviceProtocol))
            if (usb.hasPermission(d)) sb.append("  name=${d.manufacturerName} / ${d.productName}\n")
            for (i in 0 until d.interfaceCount) {
                val f = d.getInterface(i)
                val tag = if (f.interfaceClass == 7) "  <- printer" else ""
                sb.append("  interface #${f.id} alt=${f.alternateSetting} class=${f.interfaceClass} sub=${f.interfaceSubclass} proto=${f.interfaceProtocol} endpoints=${f.endpointCount}$tag\n")
                for (e in 0 until f.endpointCount) {
                    val ep = f.getEndpoint(e)
                    sb.append("    ep 0x%02x type=%d dir=%s maxPacket=%d\n".format(ep.address, ep.type, if (ep.direction == 128) "IN" else "OUT", ep.maxPacketSize))
                }
            }
        }
        return sb.toString()
    }
}
