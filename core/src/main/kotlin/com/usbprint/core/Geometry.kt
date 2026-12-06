package com.usbprint.core

/** A crop rectangle in normalised image coordinates (0..1, origin top-left), expressed on the image *as displayed* (after rotation). */
data class CropRect(val l: Double, val t: Double, val r: Double, val b: Double) {
    init { require(l >= 0.0 && t >= 0.0 && r <= 1.0 && b <= 1.0 && l < r && t < b) { "Invalid crop $l,$t,$r,$b" } }
    val w get() = r - l
    val h get() = b - t
    companion object { val FULL = CropRect(0.0, 0.0, 1.0, 1.0) }
}

object Geometry {
    fun normalizeRotation(deg: Int): Int {
        val d = ((deg % 360) + 360) % 360
        require(d % 90 == 0) { "Rotation must be a multiple of 90" }
        return d
    }

    /** Maps a crop made on the image rotated [rotation]° clockwise back onto the unrotated source image. */
    fun rotatedToSource(c: CropRect, rotation: Int): CropRect = when (normalizeRotation(rotation)) {
        0 -> c
        90 -> CropRect(c.t, 1 - c.r, c.b, 1 - c.l)
        180 -> CropRect(1 - c.r, 1 - c.b, 1 - c.l, 1 - c.t)
        else -> CropRect(1 - c.b, c.l, 1 - c.t, c.r) // 270
    }

    fun rotatedSize(w: Double, h: Double, rotation: Int): Pair<Double, Double> = if (normalizeRotation(rotation) % 180 == 0) w to h else h to w

    /** Physical size (points) of a page after rotation and cropping. */
    fun finalSize(srcWpt: Double, srcHpt: Double, rotation: Int, crop: CropRect?): Pair<Double, Double> {
        val (w, h) = rotatedSize(srcWpt, srcHpt, rotation)
        val c = crop ?: CropRect.FULL
        return w * c.w to h * c.h
    }
}

enum class NumberStyle { PLAIN, OF_TOTAL }

object Numbering {
    fun label(index: Int, total: Int, style: NumberStyle) = if (style == NumberStyle.PLAIN) "$index" else "Page $index of $total"
}

object Density {
    /** 100 = unchanged, <100 lighter (saves toner), >100 darker. Works on one 0..255 channel. */
    fun apply(v: Int, percent: Int): Int = (255 - (255 - v) * percent / 100).coerceIn(0, 255)
}

object ListMove {
    /** Moves the element at [from] to position [to] (both clamped), keeping everything else in order. */
    fun <T> move(list: List<T>, from: Int, to: Int): List<T> {
        if (from !in list.indices) return list
        val target = to.coerceIn(0, list.size - 1)
        if (target == from) return list
        val m = list.toMutableList()
        m.add(target, m.removeAt(from))
        return m
    }
}

/** Where each page of one sheet goes, and how big it is relative to the original (the "size reduction" the user sees). */
object SheetLayout {
    class PageIn(val wPt: Double, val hPt: Double, val userScalePercent: Int = 100)

    data class Placement(
        val x: Double, val y: Double, val w: Double, val h: Double,   // page rectangle in sheet pixels
        val cellX: Double, val cellY: Double, val cellW: Double, val cellH: Double,
        val scale: Double,        // applied scale vs. the page's real size (1.0 = 100 %)
        val overflows: Boolean    // extends beyond its cell (e.g. Actual size on a big page)
    ) { val scalePercent get() = Math.round(scale * 100).toInt() }

    /** Single pages follow their own orientation; N-up sheets turn landscape only when every page is landscape. */
    fun chooseLandscape(pages: List<PageIn>): Boolean =
        pages.isNotEmpty() && (if (pages.size == 1) pages[0].wPt > pages[0].hPt else pages.all { it.wPt > it.hPt })

    /**
     * @param reserveBottomPx space kept free under each cell for the page number.
     */
    fun layout(
        sheetW: Double, sheetH: Double, dpi: Double, n: Int, pages: List<PageIn>,
        mode: ScalingChoice, customPercent: Int, safeMarginMm: Double = 4.0, reserveBottomPx: Double = 0.0
    ): List<Placement> {
        val pxPerPt = dpi / 72.0
        val margin = maxOf(safeMarginMm / 25.4 * dpi, if (n > 1) minOf(sheetW, sheetH) * 0.03 else 0.0)
        val cells = Nup.cells(n, sheetW, sheetH, margin, margin / 2)
        return pages.mapIndexed { i, p ->
            val c0 = cells[i]
            val cell = Nup.Cell(c0.x, c0.y, c0.width, (c0.height - reserveBottomPx).coerceAtLeast(1.0))
            val pw = p.wPt * pxPerPt; val ph = p.hPt * pxPerPt
            val fit = minOf(cell.width / pw, cell.height / ph)
            val base = when (mode) {
                ScalingChoice.FIT -> fit
                ScalingChoice.ACTUAL -> if (n == 1) 1.0 else minOf(fit, 1.0)
                ScalingChoice.CUSTOM -> customPercent / 100.0
            }
            val s = base * p.userScalePercent / 100.0
            val w = pw * s; val h = ph * s
            Placement(
                cell.x + (cell.width - w) / 2, cell.y + (cell.height - h) / 2, w, h,
                c0.x, c0.y, c0.width, c0.height, s, w > cell.width + 1 || h > cell.height + 1
            )
        }
    }
}
