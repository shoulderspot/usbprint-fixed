package com.usbprint.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import com.usbprint.core.*

class RenderSettings(
    val scaling: ScalingChoice,
    val customPercent: Int,
    val numberUp: Int,
    val gray: Boolean,
    val density: Int,
    val numbering: NumberStyle?,
    val bitmapConfig: Bitmap.Config = Bitmap.Config.ARGB_8888,
    val maxFullPagePx: Int = 4096
)

class RenderedSheet(val bitmap: Bitmap, val placements: List<SheetLayout.Placement>, val landscape: Boolean)

/** Draws one printed sheet. The on-screen preview and the real print job use this same code, so what you see is what prints. */
class SheetRenderer(private val loader: PageLoader) {

    /** [firstNumber] is the 1-based number of the first page on this sheet (for page numbering across the whole job). */
    fun render(group: List<PageEntry>, firstNumber: Int, totalPages: Int, paperWmm: Double, paperHmm: Double, dpi: Int, rs: RenderSettings): RenderedSheet {
        val specs = group.map { e -> loader.sizePt(e).let { SheetLayout.PageIn(it.first, it.second, e.scalePercent) } }
        val landscape = SheetLayout.chooseLandscape(specs)
        val sw = Math.round((if (landscape) paperHmm else paperWmm) / 25.4 * dpi).toInt()
        val sh = Math.round((if (landscape) paperWmm else paperHmm) / 25.4 * dpi).toInt()

        val textPx = maxOf(9f * dpi / 72f, 9f)
        val reserve = if (rs.numbering != null) textPx * 1.7 else 0.0
        val placements = SheetLayout.layout(sw.toDouble(), sh.toDouble(), dpi.toDouble(), rs.numberUp, specs, rs.scaling, rs.customPercent, reserveBottomPx = reserve)

        val sheet = Bitmap.createBitmap(sw, sh, rs.bitmapConfig)
        sheet.eraseColor(Color.WHITE)
        val canvas = Canvas(sheet)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        paint.colorFilter = colorFilter(rs.gray, rs.density)
        val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = textPx; textAlign = Paint.Align.CENTER }

        group.forEachIndexed { i, entry ->
            val p = placements[i]
            val w = Math.round(p.w).toInt().coerceAtLeast(1); val h = Math.round(p.h).toInt().coerceAtLeast(1)
            val bmp = loader.render(entry, w, h, rs.bitmapConfig, rs.maxFullPagePx)
            canvas.save()
            canvas.clipRect(0f, 0f, sw.toFloat(), sh.toFloat())
            canvas.drawBitmap(bmp, Math.round(p.x).toFloat(), Math.round(p.y).toFloat(), paint)
            canvas.restore()
            bmp.recycle()
            if (rs.numbering != null) {
                val label = Numbering.label(firstNumber + i, totalPages, rs.numbering)
                canvas.drawText(label, (p.cellX + p.cellW / 2).toFloat(), (p.cellY + p.cellH - textPx * 0.45).toFloat(), numberPaint)
            }
        }
        return RenderedSheet(sheet, placements, landscape)
    }

    private fun colorFilter(gray: Boolean, density: Int): ColorMatrixColorFilter? {
        if (!gray && density == 100) return null
        val cm = ColorMatrix()
        if (gray) cm.setSaturation(0f)
        if (density != 100) {
            val d = density / 100f; val t = 255f * (1f - d) // out = 255 - (255 - in) * d
            cm.postConcat(ColorMatrix(floatArrayOf(d, 0f, 0f, 0f, t, 0f, d, 0f, 0f, t, 0f, 0f, d, 0f, t, 0f, 0f, 0f, 1f, 0f)))
        }
        return ColorMatrixColorFilter(cm)
    }
}
