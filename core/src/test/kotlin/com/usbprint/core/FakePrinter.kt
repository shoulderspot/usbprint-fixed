package com.usbprint.core

import java.io.ByteArrayOutputStream

/** In-memory "Xerox-like" IPP-USB device: an HTTP server behind a UsbPipe that answers in 64..512-byte packets. */
class FakePrinter(private val packet: Int = 64) : UsbPipe {
    val rx = ByteArrayOutputStream()
    private var tx = ByteArray(0)
    private var txPos = 0

    var state = 3
    var reasons = listOf("none")
    var failScanWith404 = false
    val receivedJobs = ArrayList<Pair<IppGroup, ByteArray>>() // job attributes + document bytes
    val jobs = ArrayList<IntArray>() // id, state
    var lastDocFormat = ""
    var sawChunkedRequest = false
    var scanPagesLeft = 2

    val sources = listOf("auto", "tray-1", "tray-2", "tray-3", "tray-4", "by-pass-tray")
    val types = listOf("stationery", "stationery-heavyweight", "cardstock", "labels", "envelope", "photographic-glossy")
    val sizes = listOf("iso_a6_105x148mm", "iso_a5_148x210mm", "iso_a4_210x297mm", "iso_a3_297x420mm", "na_legal_8.5x14in", "na_letter_8.5x11in")
    var formats = listOf("application/pdf", "image/pwg-raster", "image/jpeg", "application/octet-stream")

    override fun write(data: ByteArray, offset: Int, length: Int, timeoutMs: Int) { rx.write(data, offset, length); process() }
    override fun read(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
        if (txPos >= tx.size) return 0
        val n = minOf(length, packet, tx.size - txPos)
        System.arraycopy(tx, txPos, buffer, offset, n); txPos += n
        return n
    }
    override fun close() {}

    private fun respond(status: Int, headers: Map<String, String>, body: ByteArray, chunked: Boolean = false) {
        val h = StringBuilder("HTTP/1.1 $status ${if (status == 200) "OK" else "X"}\r\n")
        headers.forEach { (k, v) -> h.append("$k: $v\r\n") }
        val out = ByteArrayOutputStream()
        if (chunked) {
            h.append("Transfer-Encoding: chunked\r\n\r\n"); out.write(h.toString().toByteArray())
            var i = 0
            while (i < body.size) { val n = minOf(97, body.size - i); out.write("${Integer.toHexString(n)}\r\n".toByteArray()); out.write(body, i, n); out.write("\r\n".toByteArray()); i += n }
            out.write("0\r\n\r\n".toByteArray())
        } else {
            h.append("Content-Length: ${body.size}\r\n\r\n"); out.write(h.toString().toByteArray()); out.write(body)
        }
        tx = tx.copyOfRange(txPos, tx.size) + out.toByteArray(); txPos = 0
    }

    private fun process() {
        val all = rx.toByteArray()
        val headEnd = indexOf(all, "\r\n\r\n".toByteArray()); if (headEnd < 0) return
        val head = String(all, 0, headEnd, Charsets.ISO_8859_1).split("\r\n")
        val (method, path) = head[0].split(" ").let { it[0] to it[1] }
        val hdr = head.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        var p = headEnd + 4
        val body: ByteArray
        if (hdr["transfer-encoding"] == "chunked") {
            val bo = ByteArrayOutputStream()
            while (true) {
                val le = indexOf(all, "\r\n".toByteArray(), p); if (le < 0) return
                val size = String(all, p, le - p).trim().toInt(16)
                if (size == 0) { if (all.size < le + 4) return; p = le + 4; break }
                if (all.size < le + 2 + size + 2) return
                bo.write(all, le + 2, size); p = le + 2 + size + 2
            }
            body = bo.toByteArray(); sawChunkedRequest = true
        } else {
            val cl = hdr["content-length"]?.toInt() ?: 0
            if (all.size < p + cl) return
            body = all.copyOfRange(p, p + cl)
        }
        rx.reset()
        when {
            path.startsWith("/ipp/print") -> handleIpp(body)
            path.startsWith("/eSCL") -> handleEscl(method, path)
            else -> respond(404, emptyMap(), ByteArray(0))
        }
    }

    private fun ippReply(status: Int, reqId: Int, vararg groups: IppGroup, chunked: Boolean = false) {
        val g = mutableListOf(IppGroup(IppTag.OPERATION, mutableListOf(
            IppAttr("attributes-charset", IppValue.charset("utf-8")), IppAttr("attributes-natural-language", IppValue.language("en")))))
        g += groups
        respond(200, mapOf("Content-Type" to "application/ipp"), IppCodec.encode(IppMessage(status, reqId, g)), chunked)
    }

    private fun handleIpp(body: ByteArray) {
        val (msg, used) = IppCodec.decodeWithLength(body)
        val op = msg.group(IppTag.OPERATION)!!
        when (msg.code) {
            IppOp.GET_PRINTER_ATTRIBUTES -> ippReply(0, msg.requestId, printerGroup(), chunked = true)
            IppOp.PRINT_JOB -> {
                val fmt = op.string("document-format")!!
                val job = msg.group(IppTag.JOB) ?: IppGroup(IppTag.JOB)
                lastDocFormat = fmt
                // Like a real printer: reject values it did not advertise
                val mc = job["media-col"]?.first
                val src = mc?.member("media-source")?.str(); val typ = mc?.member("media-type")?.str()
                if (fmt !in formats || (src != null && src !in sources) || (typ != null && typ !in types))
                    return ippReply(0x0400, msg.requestId, IppGroup(IppTag.UNSUPPORTED))
                val id = jobs.size + 1
                jobs += intArrayOf(id, 5)
                receivedJobs += job to body.copyOfRange(used, body.size)
                ippReply(0, msg.requestId, IppGroup(IppTag.JOB, mutableListOf(
                    IppAttr("job-id", IppValue.int(id)), IppAttr("job-state", IppValue.enum(5)), IppAttr("job-state-reasons", IppValue.keyword("job-printing")))))
            }
            IppOp.GET_JOBS -> ippReply(0, msg.requestId, *jobs.filter { it[1] in 3..6 }.map {
                IppGroup(IppTag.JOB, mutableListOf(IppAttr("job-id", IppValue.int(it[0])), IppAttr("job-name", IppValue.name("job ${it[0]}")),
                    IppAttr("job-state", IppValue.enum(it[1])), IppAttr("job-media-sheets-completed", IppValue.int(2))))
            }.toTypedArray())
            IppOp.CANCEL_JOB, IppOp.HOLD_JOB, IppOp.RELEASE_JOB -> {
                val j = jobs.firstOrNull { it[0] == op.int("job-id") } ?: return ippReply(0x0406, msg.requestId)
                j[1] = when (msg.code) { IppOp.CANCEL_JOB -> 7; IppOp.HOLD_JOB -> 4; else -> 3 }
                ippReply(0, msg.requestId)
            }
            else -> ippReply(0x0501, msg.requestId)
        }
    }

    private fun printerGroup(): IppGroup {
        fun kw(n: String, v: List<String>) = IppAttr(n, v.map { IppValue.keyword(it) }.toMutableList())
        val g = IppGroup(IppTag.PRINTER)
        g.attrs += IppAttr("printer-make-and-model", IppValue.text("Xerox VersaLink C405 (fake)"))
        g.attrs += IppAttr("printer-state", IppValue.enum(state))
        g.attrs += kw("printer-state-reasons", reasons)
        g.attrs += IppAttr("printer-state-message", IppValue.text(""))
        g.attrs += IppAttr("document-format-supported", formats.map { IppValue.mime(it) }.toMutableList())
        g.attrs += kw("media-supported", sizes); g.attrs += kw("media-ready", listOf("iso_a4_210x297mm"))
        g.attrs += kw("media-source-supported", sources); g.attrs += kw("media-type-supported", types)
        g.attrs += IppAttr("media-col-supported", IppValue.keyword("media-size"))
        g.attrs += kw("sides-supported", listOf("one-sided", "two-sided-long-edge", "two-sided-short-edge"))
        g.attrs += kw("print-color-mode-supported", listOf("auto", "color", "monochrome"))
        g.attrs += IppAttr("print-quality-supported", mutableListOf(IppValue.enum(3), IppValue.enum(4), IppValue.enum(5)))
        g.attrs += IppAttr("finishings-supported", mutableListOf(IppValue.enum(3), IppValue.enum(4)))
        g.attrs += IppAttr("number-up-supported", mutableListOf(IppValue.int(1), IppValue.int(2), IppValue.int(4)))
        g.attrs += kw("print-scaling-supported", listOf("auto", "fit", "none"))
        g.attrs += IppAttr("copies-supported", IppValue.range(1, 99))
        g.attrs += IppAttr("page-ranges-supported", IppValue.bool(true))
        g.attrs += kw("multiple-document-handling-supported", listOf("separate-documents-uncollated-copies", "separate-documents-collated-copies"))
        g.attrs += IppAttr("pwg-raster-document-resolution-supported", mutableListOf(IppValue.resolution(300, 300), IppValue.resolution(600, 600)))
        g.attrs += kw("pwg-raster-document-type-supported", listOf("sgray_8", "srgb_8"))
        g.attrs += kw("marker-names", listOf("black-toner", "cyan-toner")).also { }
        g.attrs += kw("marker-types", listOf("toner", "toner"))
        g.attrs += IppAttr("marker-levels", mutableListOf(IppValue.int(if ("toner-low-warning" in reasons) 4 else 70), IppValue.int(55)))
        g.attrs += IppAttr("marker-low-levels", mutableListOf(IppValue.int(10), IppValue.int(10)))
        return g
    }

    private fun handleEscl(method: String, path: String) {
        val xml = mapOf("Content-Type" to "text/xml")
        when {
            path.endsWith("/ScannerCapabilities") -> respond(200, xml, "<scan:ScannerCapabilities/>".toByteArray())
            method == "POST" && path.endsWith("/ScanJobs") -> respond(201, mapOf("Location" to "http://localhost/eSCL/ScanJobs/1"), ByteArray(0))
            path.endsWith("/NextDocument") -> if (scanPagesLeft > 0 && !failScanWith404) {
                scanPagesLeft--; respond(200, mapOf("Content-Type" to "image/jpeg"), ByteArray(200_000) { (it % 251).toByte() })
            } else respond(404, emptyMap(), ByteArray(0))
            else -> respond(200, emptyMap(), ByteArray(0))
        }
    }

    private fun indexOf(h: ByteArray, n: ByteArray, from: Int = 0): Int {
        outer@ for (i in from..h.size - n.size) { for (j in n.indices) if (h[i + j] != n[j]) continue@outer; return i }
        return -1
    }
}
