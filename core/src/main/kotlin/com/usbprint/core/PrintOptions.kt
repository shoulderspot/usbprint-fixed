package com.usbprint.core

enum class ColorChoice { FULL_COLOR, GRAYSCALE, BLACK_WHITE }
enum class Sides { ONE_SIDED, LONG_EDGE, SHORT_EDGE }
enum class Quality(val ipp: Int) { DRAFT(3), STANDARD(4), HIGH(5) }
enum class ScalingChoice { FIT, ACTUAL, CUSTOM }
enum class TrayChoice { AUTO, TRAY_1, TRAY_2, TRAY_3, TRAY_4, BYPASS }
enum class MediaTypeChoice { PLAIN, HEAVY, CARDSTOCK, GLOSSY, ENVELOPE, LABELS }

data class PrintOptions(
    val copies: Int = 1,
    val collate: Boolean = true,
    /** Inclusive 1-based ranges; empty = all pages. */
    val pageRanges: List<IntRange> = emptyList(),
    val paper: MediaSize? = null, // null = printer default
    val tray: TrayChoice = TrayChoice.AUTO,
    val mediaType: MediaTypeChoice? = null,
    val color: ColorChoice = ColorChoice.FULL_COLOR,
    val sides: Sides = Sides.ONE_SIDED,
    val staple: Boolean = false,
    val punch: Boolean = false,
    val scaling: ScalingChoice = ScalingChoice.FIT,
    val customScalePercent: Int = 100,
    val numberUp: Int = 1,
    val quality: Quality = Quality.STANDARD
)

/** What goes into the Print-Job request, plus human-readable notes about anything the printer cannot do. */
class JobAttributes(
    val documentFormat: String,
    val operationAttrs: List<IppAttr>,
    val jobAttrs: List<IppAttr>,
    val warnings: List<String>
)

object PrintMapper {
    /** First candidate the printer actually reports, so we never send a value it will reject. */
    private fun pick(supported: Collection<String>, vararg candidates: String) = candidates.firstOrNull { it in supported }

    fun resolveSource(caps: PrinterCaps, tray: TrayChoice): String? {
        val s = caps.sources
        return when (tray) {
            TrayChoice.AUTO -> pick(s, "auto")
            TrayChoice.BYPASS -> s.firstOrNull { Regex("by.?pass|manual|multi.?purpose|mp.?tray", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            else -> {
                val n = tray.name.last()
                s.firstOrNull { Regex("^tray[-_ ]?$n$", RegexOption.IGNORE_CASE).matches(it) }
            }
        }
    }

    fun resolveType(caps: PrinterCaps, t: MediaTypeChoice): String? {
        val s = caps.types
        return when (t) {
            MediaTypeChoice.PLAIN -> pick(s, "stationery", "stationery-inkjet")
            MediaTypeChoice.HEAVY -> pick(s, "stationery-heavyweight", "cardstock")
            MediaTypeChoice.CARDSTOCK -> pick(s, "cardstock", "stationery-heavyweight")
            MediaTypeChoice.GLOSSY -> pick(s, "photographic-glossy", "stationery-coated", "photographic")
            MediaTypeChoice.ENVELOPE -> pick(s, "envelope")
            MediaTypeChoice.LABELS -> pick(s, "labels")
        }
    }

    fun chooseFormat(caps: PrinterCaps, sourceIsPdf: Boolean): String? = when {
        sourceIsPdf && caps.acceptsPdf -> "application/pdf"
        caps.acceptsPwgRaster -> "image/pwg-raster"
        caps.acceptsPdf -> "application/pdf"
        caps.acceptsPostscript -> "application/postscript"
        "image/urf" in caps.formats -> "image/urf"
        else -> null
    }

    fun build(o: PrintOptions, caps: PrinterCaps, documentFormat: String): JobAttributes {
        val warn = ArrayList<String>()
        val job = ArrayList<IppAttr>()
        val opAttrs = ArrayList<IppAttr>()

        if (o.copies > 1) {
            if (o.copies <= caps.maxCopies) job += IppAttr("copies", IppValue.int(o.copies))
            else { job += IppAttr("copies", IppValue.int(caps.maxCopies)); warn += "Printer allows at most ${caps.maxCopies} copies per job" }
            // Uncollated = all copies of page 1, then page 2... (IPP: separate documents / single document)
            if (!o.collate) {
                if ("separate-documents-uncollated-copies" in caps.collateModes) job += IppAttr("multiple-document-handling", IppValue.keyword("separate-documents-uncollated-copies"))
                else if ("uncollated" in caps.collateModes) job += IppAttr("sheet-collate", IppValue.keyword("uncollated"))
                else warn += "Uncollated output is not reported as supported; printing collated"
            } else {
                if ("separate-documents-collated-copies" in caps.collateModes) job += IppAttr("multiple-document-handling", IppValue.keyword("separate-documents-collated-copies"))
                else if ("collated" in caps.collateModes) job += IppAttr("sheet-collate", IppValue.keyword("collated"))
            }
        }

        // ---- media: size + tray + type in one media-col
        val source = if (o.tray == TrayChoice.AUTO) null else resolveSource(caps, o.tray)
        if (o.tray != TrayChoice.AUTO && source == null) warn += "${o.tray.name.replace('_', ' ').lowercase()} is not reported by this printer; using auto-select"
        val type = o.mediaType?.let { resolveType(caps, it) }
        if (o.mediaType != null && type == null) warn += "Media type ${o.mediaType.name.lowercase()} is not supported by this printer"
        val size = o.paper
        if (size != null || source != null || type != null) {
            if (caps.supportsMediaCol) {
                val members = ArrayList<Pair<String, IppValue>>()
                if (size != null) members += "media-size" to IppValue.collection(
                    "x-dimension" to IppValue.int(size.widthHundredthMm), "y-dimension" to IppValue.int(size.heightHundredthMm)
                )
                if (source != null) members += "media-source" to IppValue.keyword(source)
                if (type != null) members += "media-type" to IppValue.keyword(type)
                job += IppAttr("media-col", IppValue.collection(*members.toTypedArray()))
            } else {
                if (size?.keyword != null) job += IppAttr("media", IppValue.keyword(size.keyword))
                if (source != null || type != null) warn += "Tray and media type selection needs media-col, which this printer does not report"
            }
        }

        // ---- color
        val wantColor = when (o.color) {
            ColorChoice.FULL_COLOR -> "color"
            ColorChoice.GRAYSCALE -> "monochrome"
            ColorChoice.BLACK_WHITE -> if ("bi-level" in caps.colorModes) "bi-level" else "monochrome"
        }
        if (caps.colorModes.isEmpty() || wantColor in caps.colorModes) job += IppAttr("print-color-mode", IppValue.keyword(wantColor))
        else warn += "Color mode '$wantColor' is not supported; using printer default"
        if (o.color == ColorChoice.BLACK_WHITE && "bi-level" !in caps.colorModes) warn += "Pure black & white is not offered; using grayscale"

        // ---- sides
        val sides = when (o.sides) { Sides.ONE_SIDED -> "one-sided"; Sides.LONG_EDGE -> "two-sided-long-edge"; Sides.SHORT_EDGE -> "two-sided-short-edge" }
        if (caps.sides.isEmpty() || sides in caps.sides) job += IppAttr("sides", IppValue.keyword(sides))
        else warn += "Two-sided printing is not supported by this printer"

        // ---- finishings
        val fin = ArrayList<IppValue>()
        if (o.staple) { if (caps.canStaple) fin += IppValue.enum(4) else warn += "Stapling is not available on this printer" }
        if (o.punch) { if (caps.canPunch) fin += IppValue.enum(5) else warn += "Hole punching is not available on this printer" }
        if (fin.isNotEmpty()) job += IppAttr("finishings", fin)

        // ---- layout
        if (o.numberUp > 1) {
            if (o.numberUp in caps.numberUp) job += IppAttr("number-up", IppValue.int(o.numberUp))
            else warn += "${o.numberUp} pages per sheet is not supported by the printer; the app will lay pages out itself"
        }
        val scaling = when (o.scaling) { ScalingChoice.FIT -> "fit"; ScalingChoice.ACTUAL, ScalingChoice.CUSTOM -> "none" }
        if (caps.scaling.isEmpty() || scaling in caps.scaling) job += IppAttr("print-scaling", IppValue.keyword(scaling))
        if (o.scaling == ScalingChoice.CUSTOM) warn += "Custom scale ${o.customScalePercent}% is applied by the app before sending"

        // ---- quality
        if (caps.qualities.isEmpty() || o.quality.ipp in caps.qualities) job += IppAttr("print-quality", IppValue.enum(o.quality.ipp))

        // ---- page ranges (PDF direct only; raster/other formats are pre-cut by the app)
        if (o.pageRanges.isNotEmpty() && documentFormat == "application/pdf" && caps.supportsPageRanges) {
            job += IppAttr("page-ranges", o.pageRanges.map { IppValue.range(it.first, it.last) }.toMutableList())
        } else if (o.pageRanges.isNotEmpty()) warn += "Page ranges are applied by the app before sending"

        return JobAttributes(documentFormat, opAttrs, job, warn)
    }
}
