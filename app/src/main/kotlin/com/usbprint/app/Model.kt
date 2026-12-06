package com.usbprint.app

import com.usbprint.core.*
import java.io.File

/** A file copied into the app's private cache (so shared/gallery URIs keep working after the sender closes). */
class Source(val file: File, val isPdf: Boolean, val name: String, val baseRotation: Int = 0)

/** One printable page: a PDF page or a photo, with its own crop / rotation / size. */
data class PageEntry(
    val id: String,
    val source: Source,
    val pageIndex: Int,
    val label: String,
    val crop: CropRect? = null,        // on the rotated image, 0..1
    val rotation: Int = 0,             // extra user rotation, clockwise degrees
    val scalePercent: Int = 100        // per-page resize, relative to the layout's scale
) {
    val totalRotation get() = Geometry.normalizeRotation(source.baseRotation + rotation)
    val isEdited get() = crop != null || rotation != 0 || scalePercent != 100
}

data class JobSettings(
    val print: PrintOptions = PrintOptions(),
    val numbering: NumberStyle? = null,
    val densityPercent: Int = 100,
    val rangeText: String = ""
) {
    /** Applies the "pages to print" field (1-based positions in the page list). Throws IllegalArgumentException when malformed. */
    fun select(entries: List<PageEntry>): List<PageEntry> {
        val ranges = PageRanges.parse(rangeText)
        if (ranges.isEmpty()) return entries
        val out = entries.filterIndexed { i, _ -> ranges.any { (i + 1) in it } }
        require(out.isNotEmpty()) { "The page range selects no pages (the list has ${entries.size})" }
        return out
    }
}
