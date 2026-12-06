package com.usbprint.core

data class MediaSize(val keyword: String?, val widthHundredthMm: Int, val heightHundredthMm: Int) {
    val label: String get() = KNOWN[keyword]?.first
        ?: "${"%.0f".format(widthHundredthMm / 100.0)}×${"%.0f".format(heightHundredthMm / 100.0)} mm"

    companion object {
        /** keyword → (label, width, height) in 1/100 mm. */
        val KNOWN: Map<String, Triple<String, Int, Int>> = mapOf(
            "iso_a6_105x148mm" to Triple("A6", 10500, 14800),
            "iso_a5_148x210mm" to Triple("A5", 14800, 21000),
            "iso_a4_210x297mm" to Triple("A4", 21000, 29700),
            "iso_a3_297x420mm" to Triple("A3", 29700, 42000),
            "na_legal_8.5x14in" to Triple("Legal", 21590, 35560),
            "na_letter_8.5x11in" to Triple("Letter", 21590, 27940)
        )
        fun named(keyword: String): MediaSize? = KNOWN[keyword]?.let { MediaSize(keyword, it.second, it.third) }
        fun custom(widthMm: Double, heightMm: Double) =
            MediaSize(null, (widthMm * 100).toInt(), (heightMm * 100).toInt())
    }
}

data class PrinterCaps(
    val makeAndModel: String,
    val formats: Set<String>,
    val mediaKeywords: List<String>,
    val mediaReady: List<String>,
    val sources: List<String>,
    val types: List<String>,
    val sides: Set<String>,
    val colorModes: Set<String>,
    val qualities: Set<Int>,
    val finishings: Set<Int>,
    val numberUp: Set<Int>,
    val scaling: Set<String>,
    val maxCopies: Int,
    val collateModes: Set<String>,
    val supportsMediaCol: Boolean,
    val supportsPageRanges: Boolean,
    val rasterResolutions: List<Pair<Int, Int>>,
    val rasterTypes: Set<String>,
    val urfModes: List<String>
) {
    val acceptsPdf get() = "application/pdf" in formats
    val acceptsPwgRaster get() = "image/pwg-raster" in formats
    val acceptsPostscript get() = "application/postscript" in formats
    val canDuplex get() = sides.any { it.startsWith("two-sided") }
    val canColor get() = "color" in colorModes
    val canStaple get() = 4 in finishings || finishings.any { it in 20..29 }
    val canPunch get() = 5 in finishings || finishings.any { it in 70..89 }

    companion object {
        /** Best-guess capabilities for printers reached over plain USB (no IPP), where nothing can be queried. */
        fun legacy(name: String) = PrinterCaps(
            makeAndModel = name, formats = setOf("application/pdf", "application/postscript", "application/vnd.hp-pcl"),
            mediaKeywords = MediaSize.KNOWN.keys.toList(), mediaReady = emptyList(),
            sources = listOf("auto", "tray-1", "tray-2", "tray-3", "tray-4", "by-pass-tray"),
            types = listOf("stationery", "stationery-heavyweight", "cardstock", "labels", "envelope", "photographic-glossy"),
            sides = setOf("one-sided", "two-sided-long-edge", "two-sided-short-edge"), colorModes = setOf("color", "monochrome"),
            qualities = setOf(3, 4, 5), finishings = setOf(3, 4, 5), numberUp = setOf(1), scaling = emptySet(), maxCopies = 99,
            collateModes = emptySet(), supportsMediaCol = false, supportsPageRanges = false, rasterResolutions = emptyList(),
            rasterTypes = emptySet(), urfModes = emptyList()
        )

        fun from(g: IppGroup): PrinterCaps {
            val mediaColSup = g.strings("media-col-supported").isNotEmpty() || g["media-col-database"] != null
            val maxCopies = g["copies-supported"]?.first?.takeIf { it.tag == IppTag.RANGE }?.range()?.second ?: 1
            return PrinterCaps(
                makeAndModel = g.string("printer-make-and-model") ?: g.string("printer-name") ?: "Unknown printer",
                formats = g.strings("document-format-supported").toSet(),
                mediaKeywords = g.strings("media-supported"),
                mediaReady = g.strings("media-ready"),
                sources = g.strings("media-source-supported"),
                types = g.strings("media-type-supported"),
                sides = g.strings("sides-supported").toSet(),
                colorModes = g.strings("print-color-mode-supported").toSet(),
                qualities = g.ints("print-quality-supported").toSet(),
                finishings = g.ints("finishings-supported").toSet(),
                numberUp = g["number-up-supported"]?.values?.flatMap {
                    if (it.tag == IppTag.RANGE) it.range().let { r -> (r.first..r.second).filter { n -> n in listOf(1, 2, 4, 6, 9, 16) } } else listOf(it.int())
                }?.toSet() ?: setOf(1),
                scaling = g.strings("print-scaling-supported").toSet(),
                maxCopies = maxCopies,
                collateModes = g.strings("multiple-document-handling-supported").toSet() + g.strings("sheet-collate-supported"),
                supportsMediaCol = mediaColSup,
                supportsPageRanges = g.bool("page-ranges-supported") ?: false,
                rasterResolutions = g["pwg-raster-document-resolution-supported"]?.values?.filter { it.tag == IppTag.RESOLUTION }
                    ?.map { it.resolution().let { r -> r.first to r.second } } ?: emptyList(),
                rasterTypes = g.strings("pwg-raster-document-type-supported").toSet(),
                urfModes = g.strings("urf-supported")
            )
        }
    }

    /** Sizes to offer in the UI: what the printer reports, falling back to the six standard ones. */
    fun offeredSizes(): List<MediaSize> {
        val fromPrinter = mediaKeywords.mapNotNull { MediaSize.named(it) }.distinctBy { it.keyword }
        return fromPrinter.ifEmpty { MediaSize.KNOWN.keys.mapNotNull { MediaSize.named(it) } }
    }
}

// ------------------------------------------------------------------------- status

enum class MachineState { READY, BUSY, PAPER_JAM, OUT_OF_PAPER, LOW_TONER, OUT_OF_TONER, COVER_OPEN, OFFLINE, ERROR, UNKNOWN }

data class SupplyLevel(val name: String, val type: String, val percent: Int, val lowPercent: Int) {
    val isLow get() = percent in 0..lowPercent
}

data class PrinterStatus(
    val state: MachineState,
    val conditions: List<MachineState>,
    val message: String,
    val supplies: List<SupplyLevel>,
    val reasons: List<String>
) {
    val canPrint get() = state == MachineState.READY || state == MachineState.BUSY || state == MachineState.LOW_TONER || state == MachineState.UNKNOWN

    companion object {
        private val PRIORITY = listOf(
            MachineState.PAPER_JAM, MachineState.OUT_OF_PAPER, MachineState.COVER_OPEN, MachineState.OUT_OF_TONER,
            MachineState.ERROR, MachineState.OFFLINE, MachineState.BUSY, MachineState.LOW_TONER, MachineState.READY
        )

        fun from(g: IppGroup): PrinterStatus {
            val reasons = g.strings("printer-state-reasons").filter { it != "none" }
            val conditions = LinkedHashSet<MachineState>()
            for (raw in reasons) {
                val r = raw.removeSuffix("-error").removeSuffix("-warning").removeSuffix("-report")
                when {
                    r == "media-jam" || r == "paper-jam" || r.contains("jam") -> conditions += MachineState.PAPER_JAM
                    r == "media-empty" || r == "media-needed" || r == "input-tray-missing" -> conditions += MachineState.OUT_OF_PAPER
                    r == "media-low" -> { /* informational */ }
                    r == "cover-open" || r == "door-open" || r == "interlock-open" -> conditions += MachineState.COVER_OPEN
                    r == "toner-empty" || r == "marker-supply-empty" -> conditions += MachineState.OUT_OF_TONER
                    r == "toner-low" || r == "marker-supply-low" -> conditions += MachineState.LOW_TONER
                    r == "offline" || r == "shutdown" || r == "paused" || r == "moving-to-paused" -> conditions += MachineState.OFFLINE
                    r == "other" || raw.endsWith("-error") -> conditions += MachineState.ERROR
                }
            }
            val st = g.int("printer-state") ?: 3
            if (st == 4) conditions += MachineState.BUSY
            if (st == 5 && conditions.none { it != MachineState.BUSY && it != MachineState.LOW_TONER }) conditions += MachineState.OFFLINE

            val names = g.strings("marker-names"); val types = g.strings("marker-types")
            val levels = g.ints("marker-levels"); val lows = g.ints("marker-low-levels")
            val supplies = names.indices.mapNotNull { i ->
                val lvl = levels.getOrNull(i) ?: return@mapNotNull null
                if (lvl < 0) return@mapNotNull null // -1/-2/-3 = unknown / unsupported
                SupplyLevel(names[i], types.getOrNull(i) ?: "", lvl, lows.getOrNull(i) ?: 10)
            }
            if (supplies.any { it.type.contains("toner") && it.percent == 0 }) conditions += MachineState.OUT_OF_TONER
            else if (supplies.any { it.type.contains("toner") && it.isLow }) conditions += MachineState.LOW_TONER

            val primary = PRIORITY.firstOrNull { it in conditions } ?: MachineState.READY
            return PrinterStatus(primary, PRIORITY.filter { it in conditions }, g.string("printer-state-message") ?: "", supplies, reasons)
        }
    }
}
