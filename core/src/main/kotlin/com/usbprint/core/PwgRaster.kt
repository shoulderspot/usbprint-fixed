package com.usbprint.core

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * PWG Raster (PWG 5102.4) encoder/decoder. This is the universal fallback for printers that do not take PDF:
 * every IPP Everywhere printer must accept it. Header offsets follow the CUPS page-header layout (1796 bytes).
 */
object PwgRaster {
    const val SYNC = "RaS2"
    const val HEADER_SIZE = 1796
    const val CS_SGRAY = 18
    const val CS_SRGB = 19

    class PageSpec(
        val width: Int, val height: Int, val dpiX: Int, val dpiY: Int,
        val gray: Boolean, val duplex: Boolean = false, val tumble: Boolean = false,
        val copies: Int = 0, val quality: Int = 0, val mediaType: String = "", val pageSizeName: String = "",
        val totalPages: Int = 0
    ) {
        val bytesPerPixel get() = if (gray) 1 else 3
        val bytesPerLine get() = width * bytesPerPixel
        val pageWidthPt get() = Math.round(width * 72.0 / dpiX).toInt()
        val pageHeightPt get() = Math.round(height * 72.0 / dpiY).toInt()
    }

    fun header(s: PageSpec): ByteArray {
        val b = ByteBuffer.allocate(HEADER_SIZE) // big-endian, zero filled
        fun str(off: Int, v: String) { v.toByteArray(Charsets.US_ASCII).take(63).forEachIndexed { i, c -> b.put(off + i, c) } }
        fun int(off: Int, v: Int) { b.putInt(off, v) }
        str(0, "PwgRaster")
        str(128, s.mediaType)
        int(272, if (s.duplex) 1 else 0)
        int(276, s.dpiX); int(280, s.dpiY)
        int(340, s.copies)
        int(352, s.pageWidthPt); int(356, s.pageHeightPt)
        int(368, if (s.tumble) 1 else 0)
        int(372, s.width); int(376, s.height)
        int(384, 8); int(388, 8 * s.bytesPerPixel); int(392, s.bytesPerLine)
        int(396, 0) // chunky
        int(400, if (s.gray) CS_SGRAY else CS_SRGB)
        int(420, s.bytesPerPixel)
        int(452, s.totalPages)
        int(456, 1); int(460, 1)
        int(464, 0); int(468, 0); int(472, s.width); int(476, s.height)
        int(480, 0xFFFFFF)
        int(484, s.quality)
        str(1668, "perceptual")
        str(1732, s.pageSizeName)
        return b.array()
    }

    fun start(out: OutputStream) = out.write(SYNC.toByteArray(Charsets.US_ASCII))

    /** [row] returns the raw pixel bytes (gray or RGB) for a given row index. */
    fun writePage(out: OutputStream, s: PageSpec, row: (Int) -> ByteArray) {
        out.write(header(s))
        var y = 0
        var prev: ByteArray? = null
        var repeat = 0
        fun flush() { val p = prev ?: return; out.write(repeat - 1); compressLine(out, p, s.bytesPerPixel) }
        while (y < s.height) {
            val line = row(y++)
            require(line.size == s.bytesPerLine) { "Row ${y - 1} has ${line.size} bytes, expected ${s.bytesPerLine}" }
            if (prev != null && repeat < 256 && line.contentEquals(prev)) repeat++
            else { flush(); prev = line; repeat = 1 }
        }
        flush()
    }

    private fun compressLine(out: OutputStream, line: ByteArray, bpp: Int) {
        val n = line.size / bpp
        fun same(a: Int, b: Int): Boolean { for (k in 0 until bpp) if (line[a * bpp + k] != line[b * bpp + k]) return false; return true }
        var i = 0
        while (i < n) {
            var run = 1
            while (i + run < n && run < 128 && same(i, i + run)) run++
            if (run >= 2) { out.write(run - 1); out.write(line, i * bpp, bpp); i += run; continue }
            // literal: collect until the next run of 2+ (max 129 pixels)
            var lit = 1
            while (i + lit < n && lit < 129 && !(i + lit + 1 < n && same(i + lit, i + lit + 1))) lit++
            if (lit == 1) { out.write(0); out.write(line, i * bpp, bpp) }
            else { out.write(257 - lit); out.write(line, i * bpp, lit * bpp) }
            i += lit
        }
    }

    // ------------------------------------------------------- decoder (used by tests and the on-screen preview)

    class DecodedPage(val width: Int, val height: Int, val gray: Boolean, val pixels: ByteArray)

    fun decode(input: InputStream): List<DecodedPage> {
        val data = input.readBytes()
        require(String(data, 0, 4, Charsets.US_ASCII) == SYNC) { "Not a PWG raster stream" }
        var p = 4
        val pages = ArrayList<DecodedPage>()
        while (p + HEADER_SIZE <= data.size) {
            val h = ByteBuffer.wrap(data, p, HEADER_SIZE)
            val w = h.getInt(p + 372); val ht = h.getInt(p + 376); val bpp = h.getInt(p + 388) / 8
            p += HEADER_SIZE
            val out = ByteArrayOutputStream(w * ht * bpp)
            var rows = 0
            while (rows < ht) {
                val repeat = (data[p++].toInt() and 0xFF) + 1
                val line = ByteArray(w * bpp)
                var px = 0
                while (px < w) {
                    val c = data[p++].toInt() and 0xFF
                    if (c < 128) {
                        for (k in 0..c) { System.arraycopy(data, p, line, (px + k) * bpp, bpp) }
                        p += bpp; px += c + 1
                    } else {
                        val cnt = 257 - c
                        System.arraycopy(data, p, line, px * bpp, cnt * bpp)
                        p += cnt * bpp; px += cnt
                    }
                }
                repeat(repeat) { out.write(line) }
                rows += repeat
            }
            pages += DecodedPage(w, ht, bpp == 1, out.toByteArray())
        }
        return pages
    }
}
