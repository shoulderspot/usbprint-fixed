package com.usbprint.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.usbprint.core.CropRect
import com.usbprint.core.Geometry
import java.io.File

/**
 * Renders a single page with its crop and rotation applied, at an exact pixel size.
 * Not thread-safe by itself: every public method is synchronized because PdfRenderer allows one open page at a time.
 */
class PageLoader : AutoCloseable {
    private class Pdf(val fd: ParcelFileDescriptor, val renderer: PdfRenderer)
    private val pdfs = HashMap<File, Pdf>()
    private val naturalCache = HashMap<String, Pair<Double, Double>>()

    private fun pdf(f: File) = pdfs.getOrPut(f) { ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).let { Pdf(it, PdfRenderer(it)) } }

    @Synchronized
    fun naturalSizePt(e: PageEntry): Pair<Double, Double> = naturalCache.getOrPut("${e.source.file.path}#${e.pageIndex}") {
        if (e.source.isPdf) pdf(e.source.file).renderer.openPage(e.pageIndex).use { it.width.toDouble() to it.height.toDouble() }
        else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(e.source.file.absolutePath, o)
            o.outWidth * 72.0 / PHOTO_DPI to o.outHeight * 72.0 / PHOTO_DPI // photos are assumed to be 300 dpi
        }
    }

    /** Printed size in points after rotation and crop (before layout scaling). */
    @Synchronized
    fun sizePt(e: PageEntry): Pair<Double, Double> = naturalSizePt(e).let { Geometry.finalSize(it.first, it.second, e.totalRotation, e.crop) }

    @Synchronized
    fun pageCount(f: File): Int = pdf(f).renderer.pageCount

    /** Renders [e] (crop and rotation applied) into a bitmap that is exactly [wPx]×[hPx]. */
    @Synchronized
    fun render(e: PageEntry, wPx: Int, hPx: Int, config: Bitmap.Config = Bitmap.Config.ARGB_8888, maxFullPagePx: Int = MAX_FULL_PAGE_PX): Bitmap {
        val rot = e.totalRotation
        val src: CropRect = Geometry.rotatedToSource(e.crop ?: CropRect.FULL, rot)
        // size of the un-rotated region we must produce so that, after rotating, the result is wPx × hPx
        val rw = (if (rot % 180 == 0) wPx else hPx).coerceAtLeast(1)
        val rh = (if (rot % 180 == 0) hPx else wPx).coerceAtLeast(1)
        val region = if (e.source.isPdf) renderPdfRegion(e, src, rw, rh, config, maxFullPagePx) else decodeImageRegion(e.source.file, src, rw, rh, config)
        val rotated = if (rot == 0) region else Bitmap.createBitmap(region, 0, 0, region.width, region.height, Matrix().apply { postRotate(rot.toFloat()) }, true).also { if (it !== region) region.recycle() }
        return if (rotated.width == wPx && rotated.height == hPx) rotated
        else Bitmap.createScaledBitmap(rotated, wPx.coerceAtLeast(1), hPx.coerceAtLeast(1), true).also { if (it !== rotated) rotated.recycle() }
    }

    private fun renderPdfRegion(e: PageEntry, src: CropRect, rw: Int, rh: Int, config: Bitmap.Config, maxFullPagePx: Int): Bitmap {
        // Render the whole page large enough that the cropped part has the wanted resolution, then cut the crop out.
        // (Capped, so a tiny crop of a page cannot exhaust memory.)
        var fullW = Math.ceil(rw / src.w).toInt(); var fullH = Math.ceil(rh / src.h).toInt()
        val big = maxOf(fullW, fullH)
        if (big > maxFullPagePx) { val k = maxFullPagePx.toDouble() / big; fullW = (fullW * k).toInt().coerceAtLeast(1); fullH = (fullH * k).toInt().coerceAtLeast(1) }
        val full = Bitmap.createBitmap(fullW, fullH, config)
        full.eraseColor(Color.WHITE)
        pdf(e.source.file).renderer.openPage(e.pageIndex).use { it.render(full, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT) }
        val l = Math.round(src.l * fullW).toInt().coerceIn(0, fullW - 1); val t = Math.round(src.t * fullH).toInt().coerceIn(0, fullH - 1)
        val r = Math.round(src.r * fullW).toInt().coerceIn(l + 1, fullW); val b = Math.round(src.b * fullH).toInt().coerceIn(t + 1, fullH)
        val part = if (l == 0 && t == 0 && r == fullW && b == fullH) full else Bitmap.createBitmap(full, l, t, r - l, b - t).also { full.recycle() }
        return if (part.width == rw && part.height == rh) part else Bitmap.createScaledBitmap(part, rw, rh, true).also { if (it !== part) part.recycle() }
    }

    @Suppress("DEPRECATION")
    private fun decodeImageRegion(file: File, src: CropRect, outW: Int, outH: Int, config: Bitmap.Config): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val iw = bounds.outWidth; val ih = bounds.outHeight
        val rect = Rect(Math.floor(src.l * iw).toInt().coerceIn(0, iw - 1), Math.floor(src.t * ih).toInt().coerceIn(0, ih - 1),
            Math.ceil(src.r * iw).toInt().coerceIn(1, iw), Math.ceil(src.b * ih).toInt().coerceIn(1, ih))
        var sample = 1
        while (rect.width() / (sample * 2) >= outW && rect.height() / (sample * 2) >= outH) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = config }
        val dec = BitmapRegionDecoder.newInstance(file.absolutePath, false)
        val bmp = try { dec?.decodeRegion(rect, opts) } finally { dec?.recycle() }
            ?: BitmapFactory.decodeFile(file.absolutePath, opts)?.let { full -> Bitmap.createBitmap(full, rect.left / sample, rect.top / sample, (rect.width() / sample).coerceAtLeast(1), (rect.height() / sample).coerceAtLeast(1)) }
            ?: throw IllegalStateException("Cannot decode ${file.name}")
        return if (bmp.width == outW && bmp.height == outH) bmp else Bitmap.createScaledBitmap(bmp, outW, outH, true).also { if (it !== bmp) bmp.recycle() }
    }

    @Synchronized
    override fun close() {
        pdfs.values.forEach { runCatching { it.renderer.close() }; runCatching { it.fd.close() } }
        pdfs.clear()
    }

    private companion object { const val PHOTO_DPI = 300.0; const val MAX_FULL_PAGE_PX = 4096 }
}
