package com.usbprint.app

import android.hardware.usb.UsbDeviceConnection
import com.usbprint.core.*
import java.io.File
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock

class PrintOutcome(val jobId: Int?, val warnings: List<String>)

/** One open printer: IPP-USB (several parallel HTTP channels) or a raw USB pipe with PJL. */
class PrinterSession(val candidate: UsbPrinterManager.Candidate, private val conn: UsbDeviceConnection, private val pipes: List<UsbBulkPipe>) : AutoCloseable {
    private class Channel(val http: HttpOverPipe) {
        val ipp = IppClient(http)
        val escl = EsclClient(http)
        val lock = ReentrantLock()
    }

    val protocol get() = candidate.protocol
    val isIpp get() = candidate.protocol == 4
    private val channels = if (isIpp) pipes.map { Channel(HttpOverPipe(it)) } else emptyList()
    private val raw: UsbBulkPipe? = if (isIpp) null else pipes.first()
    var caps: PrinterCaps? = null
        private set

    /** Uses a free channel; the last one is preferred for status/queue calls so a running upload on channel 0 is not blocked. */
    private fun <T> withChannel(statusCall: Boolean = false, block: (Channel) -> T): T {
        val order = if (statusCall) channels.reversed() else channels
        val ch = order.firstOrNull { it.lock.tryLock() } ?: order.first().also { it.lock.lock() }
        try { return block(ch) } finally { ch.lock.unlock() }
    }

    fun connect(): PrinterCaps {
        val c = if (isIpp) withChannel(true) { PrinterCaps.from(it.ipp.getPrinterAttributes()) } else PrinterCaps.legacy(candidate.title)
        caps = c
        return c
    }

    fun status(): PrinterStatus {
        if (isIpp) return withChannel(true) {
            PrinterStatus.from(it.ipp.getPrinterAttributes(listOf("printer-state", "printer-state-reasons", "printer-state-message",
                "marker-names", "marker-types", "marker-levels", "marker-low-levels")))
        }
        if (protocol != 2) return PrinterStatus(MachineState.UNKNOWN, listOf(MachineState.UNKNOWN), "Status is not available over a one-way USB connection", emptyList(), emptyList())
        val p = raw!!
        p.write(Pjl.statusQuery())
        val buf = ByteArray(4096); val sb = StringBuilder()
        val deadline = System.currentTimeMillis() + 2000
        while (System.currentTimeMillis() < deadline) {
            val n = p.read(buf, 0, buf.size, 300)
            if (n < 0) throw IOException("USB device disconnected")
            if (n > 0) sb.append(String(buf, 0, n, Charsets.ISO_8859_1))
            if (sb.contains('\u000C')) break
        }
        val st = if (sb.isEmpty()) MachineState.UNKNOWN else Pjl.parseStatus(sb.toString())
        return PrinterStatus(st, listOf(st), if (sb.isEmpty()) "No answer to PJL status query" else "", emptyList(), emptyList())
    }

    fun print(file: File, mime: String, options: PrintOptions, jobName: String): PrintOutcome {
        val c = caps ?: connect()
        if (isIpp) {
            val attrs = PrintMapper.build(options, c, mime)
            val info = withChannel { ch -> file.inputStream().use { ch.ipp.printJob(it, file.length(), jobName, attrs) } }
            return PrintOutcome(info.id.takeIf { it > 0 }, attrs.warnings)
        }
        val lang = when (mime) {
            "application/pdf" -> Pjl.Language.PDF
            "application/postscript" -> Pjl.Language.POSTSCRIPT
            else -> Pjl.Language.PCL
        }
        val hdr = Pjl.header(options, lang, jobName)
        val ftr = Pjl.footer(jobName)
        val pipe = raw!!
        pipe.write(hdr, 0, hdr.size, 60_000)
        val buf = ByteArray(64 * 1024)
        file.inputStream().use { ins ->
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                pipe.write(buf, 0, n, 60_000)
            }
        }
        pipe.write(ftr, 0, ftr.size, 60_000)
        return PrintOutcome(null, listOf("Sent over raw USB. Job tracking is not available in this mode."))
    }

    /** Sends a small test page in the best format the printer accepts. */
    fun testPrint(cacheDir: File, options: PrintOptions): PrintOutcome {
        val c = caps ?: connect()
        val lines = listOf("USB Copier Print – test page", "Printer: ${c.makeAndModel}", "Connection: ${candidate.protocolLabel}",
            "Tray: ${options.tray}   Color: ${options.color}   Sides: ${options.sides}", "If you can read this, the USB link works.")
        val (bytes, mime, ext) = when {
            c.acceptsPdf -> Triple(TestDocuments.pdf("Test page", lines), "application/pdf", "pdf")
            c.acceptsPwgRaster -> Triple(TestDocuments.pwgTestPage(1240, 1754, 150, options.color != ColorChoice.FULL_COLOR), "image/pwg-raster", "pwg")
            c.acceptsPostscript -> Triple(TestDocuments.postscript("Test page", lines), "application/postscript", "ps")
            else -> Triple(TestDocuments.pcl("Test page", lines), "application/vnd.hp-pcl", "pcl")
        }
        val f = File(cacheDir, "test.$ext").apply { writeBytes(bytes) }
        return print(f, mime, options.copy(numberUp = 1, pageRanges = emptyList()), "Test page")
    }

    fun jobs(): List<JobInfo> = if (isIpp) withChannel(true) { it.ipp.getJobs() } else emptyList()
    fun cancelJob(id: Int) { if (isIpp) withChannel(true) { it.ipp.cancelJob(id) } }
    fun holdJob(id: Int) { if (isIpp) withChannel(true) { it.ipp.holdJob(id) } }
    fun releaseJob(id: Int) { if (isIpp) withChannel(true) { it.ipp.releaseJob(id) } }

    /** Scans over USB via eSCL. Throws a readable error if the machine does not offer it. */
    fun scan(settings: ScanSettings): List<ByteArray> {
        if (!isIpp) throw IOException("Scanning needs IPP-over-USB. This connection is raw printing only.")
        return withChannel(true) { it.escl.capabilities(); it.escl.scan(settings) }
    }

    override fun close() {
        pipes.forEach { runCatching { it.close() } }
        runCatching { conn.close() }
    }
}
