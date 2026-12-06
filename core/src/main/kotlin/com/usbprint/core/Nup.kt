package com.usbprint.core

/** Layout math for N pages per sheet (2/4/6/9/16-up), used when the printer cannot do it itself. */
object Nup {
    data class Cell(val x: Double, val y: Double, val width: Double, val height: Double)

    /** Grid (columns, rows) for [n] pages per sheet; landscape sheets get wider grids. */
    fun grid(n: Int, landscapeSheet: Boolean): Pair<Int, Int> {
        val (c, r) = when (n) { 1 -> 1 to 1; 2 -> 1 to 2; 4 -> 2 to 2; 6 -> 2 to 3; 9 -> 3 to 3; 16 -> 4 to 4; else -> throw IllegalArgumentException("Unsupported N-up: $n") }
        return if (landscapeSheet && c != r) r to c else c to r
    }

    /** Cell rectangles in reading order (left→right, top→bottom), origin top-left, with a [gap] between cells. */
    fun cells(n: Int, sheetW: Double, sheetH: Double, margin: Double = 0.0, gap: Double = 0.0): List<Cell> {
        val (cols, rows) = grid(n, sheetW > sheetH)
        val cw = (sheetW - 2 * margin - gap * (cols - 1)) / cols
        val ch = (sheetH - 2 * margin - gap * (rows - 1)) / rows
        return (0 until rows).flatMap { r -> (0 until cols).map { c -> Cell(margin + c * (cw + gap), margin + r * (ch + gap), cw, ch) } }
    }

    /** Scale and offset to fit a page of [pw]×[ph] into [cell], centred, never enlarging beyond 100% unless [allowEnlarge]. */
    fun fit(pw: Double, ph: Double, cell: Cell, allowEnlarge: Boolean = false): Triple<Double, Double, Double> {
        var s = minOf(cell.width / pw, cell.height / ph)
        if (!allowEnlarge) s = minOf(s, 1.0)
        return Triple(s, cell.x + (cell.width - pw * s) / 2, cell.y + (cell.height - ph * s) / 2)
    }
}
