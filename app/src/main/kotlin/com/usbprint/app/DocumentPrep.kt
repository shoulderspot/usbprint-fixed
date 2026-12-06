package com.usbprint.app

import android.content.Context
import android.graphics.Bitmap
import com.usbprint.core.*
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * Turns the page list into the bytes the printer receives.
 * An untouched PDF is passed straight through (vector quality). Anything edited – cropped, rotated, resized, numbered,
 * several files merged, N-up the printer cannot do – is rendered here at 150-300 dpi and sent as JPEG-in-PDF (or PWG raster).
 */
class DocumentPrep(ctx: Context) {
    class Prepared(val file: File, val mime: String, val sheets: Int, val options: PrintOptions, val notes: List<String>)

    private val cache = File(ctx.cacheDir, "print").apply { mkdirs() }

    fun prepare(all: List<PageEntry>, js: JobSettings, caps: PrinterCaps, progress: (done: Int, total: Int) -> Unit = { _, _ -> }): Prepared {
        val entries = js.select(all)
        if (entries.isEmpty()) throw IOException("There are no pages to print")
        val o = js.print
        PageLoader().use { loader ->
            val first = entries[0].source
            val untouched = first.isPdf && entries.all { it.source === first && !it.isEdited } &&
                entries.map { it.pageIndex } == (0 until loader.pageCount(first.file)).toList() &&
                js.numbering == null && js.densityPercent == 100 && o.scaling != ScalingChoice.CUSTOM &&
                (o.numberUp <= 1 || o.numberUp in caps.numberUp) && caps.acceptsPdf
            if (untouched) return Prepared(first.file, "application/pdf", entries.size, o, emptyList())

            val toPdf = caps.acceptsPdf
            if (!toPdf && !caps.acceptsPwgRaster) throw IOException("This printer accepts neither PDF nor PWG raster over IPP; the PCL/PostScript fallback is not implemented yet.")
            val paper = o.paper ?: MediaSize.named("iso_a4_210x297mm")!!
            val pw = paper.widthHundredthMm / 100.0; val ph = paper.heightHundredthMm / 100.0
            val n = if (o.numberUp in setOf(1, 2, 4, 6, 9, 16)) o.numberUp else 1
            val groups = entries.chunked(n)
            val budget = MemoryBudget.plan(o.quality, groups.size, toPdf, caps.rasterResolutions)
            val dpi = budget.dpi
            val grayOut = o.color != ColorChoice.FULL_COLOR
            val rs = RenderSettings(o.scaling, o.customScalePercent, n, grayOut, js.densityPercent, js.numbering, budget.config, budget.maxFullPagePx)
            val renderer = SheetRenderer(loader)
            val out = File(cache, if (toPdf) "job.pdf" else "job.pwg")
            val gray8 = grayOut && (caps.rasterTypes.isEmpty() || "sgray_8" in caps.rasterTypes)
            val threshold = o.color == ColorChoice.BLACK_WHITE && "bi-level" !in caps.colorModes
            val jpegQuality = if (o.quality == Quality.HIGH) 92 else 85

            try {
                val jb = if (toPdf) ByteArrayOutputStream(64 * 1024) else null
                BufferedOutputStream(out.outputStream(), 1 shl 16).use { os ->
                    val pdf = if (toPdf) JpegPdfWriter(os) else null
                    if (!toPdf) PwgRaster.start(os)
                    var number = 1
                    groups.forEachIndexed { gi, group ->
                        progress(gi, groups.size)
                        val sheet = renderer.render(group, number, entries.size, pw, ph, dpi, rs)
                        number += group.size
                        val bmp = sheet.bitmap
                        try {
                            if (pdf != null && jb != null) {
                                jb.reset()
                                bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality, jb)
                                pdf.addPage(bmp.width * 72.0 / dpi, bmp.height * 72.0 / dpi, jb.toByteArray(), bmp.width, bmp.height)
                            } else {
                                val spec = PwgRaster.PageSpec(bmp.width, bmp.height, dpi, dpi, gray8, duplex = o.sides != Sides.ONE_SIDED, tumble = o.sides == Sides.SHORT_EDGE, totalPages = groups.size)
                                val px = IntArray(bmp.width)
                                PwgRaster.writePage(os, spec) { y -> bmp.getPixels(px, 0, bmp.width, 0, y, bmp.width, 1); toRow(px, gray8, threshold) }
                            }
                        } finally { bmp.recycle() }
                    }
                    pdf?.finish()
                    progress(groups.size, groups.size)
                }
            } catch (t: Throwable) {
                out.delete()
                throw t
            }
            val notes = arrayListOf("Rendered on the phone at $dpi dpi" + if (n > 1) ", $n pages per sheet" else "")
            budget.note?.let { notes.add(it) }
            // Layout, scaling and page selection are done: tell the printer to print as-is.
            val sent = o.copy(numberUp = 1, pageRanges = emptyList(), scaling = ScalingChoice.ACTUAL, customScalePercent = 100, paper = paper)
            return Prepared(out, if (toPdf) "application/pdf" else "image/pwg-raster", groups.size, sent, notes)
        }
    }

    private fun toRow(px: IntArray, gray: Boolean, threshold: Boolean): ByteArray {
        if (gray) return ByteArray(px.size) { i ->
            val c = px[i]
            val g = (android.graphics.Color.red(c) * 299 + android.graphics.Color.green(c) * 587 + android.graphics.Color.blue(c) * 114) / 1000
            (if (threshold) (if (g < 128) 0 else 255) else g).toByte()
        }
        val out = ByteArray(px.size * 3)
        for (i in px.indices) { val c = px[i]; out[i * 3] = android.graphics.Color.red(c).toByte(); out[i * 3 + 1] = android.graphics.Color.green(c).toByte(); out[i * 3 + 2] = android.graphics.Color.blue(c).toByte() }
        return out
    }
}
