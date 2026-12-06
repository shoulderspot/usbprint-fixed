package com.usbprint.core

import java.io.OutputStream

/**
 * Streaming PDF writer that embeds each page as a JPEG (DCTDecode). Printing a rendered multi-page job this way is ~20x smaller than
 * letting Android's PdfDocument store lossless bitmaps, which matters when everything goes over a USB cable.
 */
class JpegPdfWriter(private val out: OutputStream) {
    private var pos = 0L
    private val offsets = ArrayList<Long>() // offsets[i] = byte offset of object i+1
    private var pageCount = 0

    private fun w(s: String) { val b = s.toByteArray(Charsets.ISO_8859_1); out.write(b); pos += b.size }
    private fun w(b: ByteArray) { out.write(b); pos += b.size }
    private fun obj(id: Int, body: () -> Unit) { while (offsets.size < id) offsets.add(-1); offsets[id - 1] = pos; w("$id 0 obj\n"); body(); w("\nendobj\n") }

    init { w("%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n") }

    /** Object ids: 1 catalog, 2 page tree, then three per page (page, content, image). */
    fun addPage(widthPt: Double, heightPt: Double, jpeg: ByteArray, pxW: Int, pxH: Int, gray: Boolean = false) {
        val base = 3 + pageCount * 3
        val wf = "%.2f".format(java.util.Locale.ROOT, widthPt); val hf = "%.2f".format(java.util.Locale.ROOT, heightPt)
        obj(base) { w("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $wf $hf] /Resources << /XObject << /Im0 ${base + 2} 0 R >> >> /Contents ${base + 1} 0 R >>") }
        val content = "q $wf 0 0 $hf 0 0 cm /Im0 Do Q"
        obj(base + 1) { w("<< /Length ${content.length} >>\nstream\n$content\nendstream") }
        obj(base + 2) {
            w("<< /Type /XObject /Subtype /Image /Width $pxW /Height $pxH /ColorSpace /${if (gray) "DeviceGray" else "DeviceRGB"} /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpeg.size} >>\nstream\n")
            w(jpeg); w("\nendstream")
        }
        pageCount++
    }

    fun finish() {
        require(pageCount > 0) { "PDF has no pages" }
        obj(1) { w("<< /Type /Catalog /Pages 2 0 R >>") }
        obj(2) { w("<< /Type /Pages /Count $pageCount /Kids [${(0 until pageCount).joinToString(" ") { "${3 + it * 3} 0 R" }}] >>") }
        val xref = pos
        w("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { w(String.format(java.util.Locale.ROOT, "%010d 00000 n \n", it)) }
        w("trailer\n<< /Size ${offsets.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        out.flush()
    }
}
