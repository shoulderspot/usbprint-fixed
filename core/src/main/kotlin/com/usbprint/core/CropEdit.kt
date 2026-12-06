package com.usbprint.core

enum class CropHandle { NONE, MOVE, TL, TR, BL, BR, LEFT, RIGHT, TOP, BOTTOM }

/** Touch logic of the crop editor, kept free of UI code so it can be tested. All crop values are normalised 0..1. */
object CropEdit {
    /**
     * Which handle is under the finger? (px,py) is in view pixels; the image occupies (ox,oy,iw,ih) in the view.
     * Corners win over edges, edges over the inside, so small crops can still be grabbed.
     */
    fun hit(px: Double, py: Double, c: CropRect, ox: Double, oy: Double, iw: Double, ih: Double, slop: Double): CropHandle {
        val l = ox + c.l * iw; val r = ox + c.r * iw; val t = oy + c.t * ih; val b = oy + c.b * ih
        fun near(a: Double, v: Double) = Math.abs(a - v) <= slop
        val inX = px in (l - slop)..(r + slop); val inY = py in (t - slop)..(b + slop)
        if (near(px, l) && near(py, t)) return CropHandle.TL
        if (near(px, r) && near(py, t)) return CropHandle.TR
        if (near(px, l) && near(py, b)) return CropHandle.BL
        if (near(px, r) && near(py, b)) return CropHandle.BR
        if (near(px, l) && inY) return CropHandle.LEFT
        if (near(px, r) && inY) return CropHandle.RIGHT
        if (near(py, t) && inX) return CropHandle.TOP
        if (near(py, b) && inX) return CropHandle.BOTTOM
        if (px in l..r && py in t..b) return CropHandle.MOVE
        return CropHandle.NONE
    }

    /** Like coerceIn but never throws, even when rounding makes lo slightly larger than hi. */
    private fun clamp(v: Double, lo: Double, hi: Double) = Math.max(lo, Math.min(hi, v))

    /** Applies a drag of (dx, dy) (normalised) to [handle]. The result is always valid and at least [minSize] in each direction. */
    fun drag(c: CropRect, handle: CropHandle, dx: Double, dy: Double, minSize: Double = 0.05): CropRect {
        var l = c.l; var t = c.t; var r = c.r; var b = c.b
        if (handle == CropHandle.MOVE) {
            val w = r - l; val h = b - t
            l = clamp(l + dx, 0.0, 1.0 - w); r = Math.min(1.0, l + w)
            t = clamp(t + dy, 0.0, 1.0 - h); b = Math.min(1.0, t + h)
        } else {
            if (handle == CropHandle.TL || handle == CropHandle.BL || handle == CropHandle.LEFT) l = clamp(l + dx, 0.0, Math.max(0.0, r - minSize))
            if (handle == CropHandle.TR || handle == CropHandle.BR || handle == CropHandle.RIGHT) r = clamp(r + dx, Math.min(1.0, l + minSize), 1.0)
            if (handle == CropHandle.TL || handle == CropHandle.TR || handle == CropHandle.TOP) t = clamp(t + dy, 0.0, Math.max(0.0, b - minSize))
            if (handle == CropHandle.BL || handle == CropHandle.BR || handle == CropHandle.BOTTOM) b = clamp(b + dy, Math.min(1.0, t + minSize), 1.0)
        }
        if (r <= l) r = Math.min(1.0, l + 1e-6)
        if (b <= t) b = Math.min(1.0, t + 1e-6)
        return CropRect(l, t, r, b)
    }

    /** Largest centred crop whose width:height equals [ratio] in *pixels* of an image with width:height = [imageAspect]. */
    fun withAspect(imageAspect: Double, ratio: Double): CropRect {
        val rel = ratio / imageAspect // desired (w/h) in normalised units
        val w: Double; val h: Double
        if (rel >= 1.0) { w = 1.0; h = 1.0 / rel } else { h = 1.0; w = rel }
        return CropRect((1 - w) / 2, (1 - h) / 2, (1 + w) / 2, (1 + h) / 2)
    }
}
