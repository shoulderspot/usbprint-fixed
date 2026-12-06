package com.usbprint.core

import java.io.ByteArrayOutputStream

/** Tiny documents for "send a test page" in each language a printer might understand. */
object TestDocuments {
    /** A valid one-page PDF built by hand (no library), with a cross-reference table. */
    fun pdf(title: String, lines: List<String>, widthPt: Int = 595, heightPt: Int = 842): ByteArray {
        fun esc(s: String) = s.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)").filter { it.code in 32..126 }
        val content = StringBuilder()
        content.append("0.1 0.3 0.8 rg 40 ${heightPt - 110} ${widthPt - 80} 70 re f\n")
        content.append("BT /F2 28 Tf 1 1 1 rg 56 ${heightPt - 85} Td (${esc(title)}) Tj ET\n")
        content.append("0 g 0.5 w 40 ${heightPt - 130} m ${widthPt - 40} ${heightPt - 130} l S\n")
        var y = heightPt - 170
        for (l in lines) { content.append("BT /F1 14 Tf 0 g 56 $y Td (${esc(l)}) Tj ET\n"); y -= 24 }
        // alignment squares + a black and a gray bar to judge color vs. mono output
        content.append("0 g 56 80 60 40 re f 0.5 g 150 80 60 40 re f 0.8 0.1 0.1 rg 244 80 60 40 re f 0.1 0.6 0.2 rg 338 80 60 40 re f\n")
        val stream = content.toString().toByteArray(Charsets.ISO_8859_1)

        val objs = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $widthPt $heightPt] /Contents 4 0 R /Resources << /Font << /F1 5 0 R /F2 6 0 R >> >> >>",
            null, // content stream
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>"
        )
        val out = ByteArrayOutputStream()
        val offsets = ArrayList<Int>()
        out.write("%PDF-1.4\n".toByteArray())
        objs.forEachIndexed { i, body ->
            offsets += out.size()
            out.write("${i + 1} 0 obj\n".toByteArray())
            if (body == null) { out.write("<< /Length ${stream.size} >>\nstream\n".toByteArray()); out.write(stream); out.write("\nendstream".toByteArray()) }
            else out.write(body.toByteArray())
            out.write("\nendobj\n".toByteArray())
        }
        val xref = out.size()
        out.write("xref\n0 ${objs.size + 1}\n0000000000 65535 f \n".toByteArray())
        offsets.forEach { out.write(String.format("%010d 00000 n \n", it).toByteArray()) }
        out.write("trailer\n<< /Size ${objs.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n".toByteArray())
        return out.toByteArray()
    }

    fun postscript(title: String, lines: List<String>): ByteArray {
        fun esc(s: String) = s.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)").filter { it.code in 32..126 }
        val sb = StringBuilder("%!PS-Adobe-3.0\n/Helvetica-Bold findfont 28 scalefont setfont 56 760 moveto (${esc(title)}) show\n")
        sb.append("/Helvetica findfont 14 scalefont setfont\n")
        var y = 720
        for (l in lines) { sb.append("56 $y moveto (${esc(l)}) show\n"); y -= 24 }
        sb.append("0 setgray 56 80 60 40 rectfill 0.5 setgray 150 80 60 40 rectfill\nshowpage\n")
        return sb.toString().toByteArray()
    }

    /** Plain PCL 5 text page – the lowest common denominator for old laser printers. */
    fun pcl(title: String, lines: List<String>): ByteArray {
        val esc = "\u001B"
        val sb = StringBuilder("${esc}E${esc}&l26A${esc}&l0O${esc}(10U${esc}(s0p12h12v0s3T")
        sb.append(title).append("\r\n\r\n").append("${esc}(s0p10h10v0s0T")
        lines.forEach { sb.append(it).append("\r\n") }
        sb.append("\u000C${esc}E")
        return sb.toString().toByteArray(Charsets.ISO_8859_1)
    }

    /** Gray/RGB test pattern as PWG raster, for printers that accept nothing else. */
    fun pwgTestPage(widthPx: Int, heightPx: Int, dpi: Int, gray: Boolean): ByteArray {
        val spec = PwgRaster.PageSpec(widthPx, heightPx, dpi, dpi, gray)
        val out = ByteArrayOutputStream()
        PwgRaster.start(out)
        PwgRaster.writePage(out, spec) { y ->
            val line = ByteArray(spec.bytesPerLine) { 255.toByte() }
            val margin = widthPx / 12
            val inBar = y in heightPx / 2 until heightPx / 2 + heightPx / 12
            val inFrame = y in margin..margin + 4 || y in heightPx - margin - 4..heightPx - margin
            for (x in 0 until widthPx) {
                val v = when {
                    inFrame && x in margin..widthPx - margin -> 0
                    x in margin..margin + 4 || x in widthPx - margin - 4..widthPx - margin -> if (y in margin..heightPx - margin) 0 else 255
                    inBar -> ((x - margin).coerceIn(0, widthPx) * 255 / (widthPx - 2 * margin).coerceAtLeast(1)).coerceIn(0, 255)
                    else -> 255
                }
                if (gray) line[x] = v.toByte() else { line[x * 3] = v.toByte(); line[x * 3 + 1] = v.toByte(); line[x * 3 + 2] = v.toByte() }
            }
            line
        }
        return out.toByteArray()
    }
}
