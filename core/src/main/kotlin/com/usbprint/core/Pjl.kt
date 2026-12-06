package com.usbprint.core

/**
 * Raw-USB fallback (interface protocol 1/2) for printers without IPP-USB. Wraps a PCL/PostScript/PDF payload in PJL
 * job control. Xerox devices honour the common PJL variables; anything a model ignores is simply skipped by the printer.
 */
object Pjl {
    private const val UEL = "\u001B%-12345X"

    enum class Language(val pjl: String) { PCL("PCL"), POSTSCRIPT("POSTSCRIPT"), PDF("PDF") }

    fun header(o: PrintOptions, language: Language, jobName: String = "UsbPrint"): ByteArray {
        val h = StringBuilder(UEL).append("@PJL JOB NAME=\"").append(jobName.filter { it.isLetterOrDigit() || it == ' ' || it == '-' || it == '_' }.take(40)).append("\"\r\n")
        h.append("@PJL SET QTY=${o.copies.coerceIn(1, 999)}\r\n")
        h.append("@PJL SET COPIES=${o.copies.coerceIn(1, 999)}\r\n")
        h.append("@PJL SET DUPLEX=${if (o.sides == Sides.ONE_SIDED) "OFF" else "ON"}\r\n")
        if (o.sides != Sides.ONE_SIDED) h.append("@PJL SET BINDING=${if (o.sides == Sides.LONG_EDGE) "LONGEDGE" else "SHORTEDGE"}\r\n")
        h.append("@PJL SET RENDERMODE=${if (o.color == ColorChoice.FULL_COLOR) "COLOR" else "GRAYSCALE"}\r\n")
        h.append("@PJL SET RESOLUTION=${when (o.quality) { Quality.DRAFT -> 300; Quality.STANDARD -> 600; Quality.HIGH -> 1200 }}\r\n")
        h.append("@PJL SET ECONOMODE=${if (o.quality == Quality.DRAFT) "ON" else "OFF"}\r\n")
        o.paper?.let { p -> paperCode(p)?.let { h.append("@PJL SET PAPER=$it\r\n") } }
        h.append("@PJL SET MEDIASOURCE=${when (o.tray) {
            TrayChoice.AUTO -> "AUTO"; TrayChoice.TRAY_1 -> "TRAY1"; TrayChoice.TRAY_2 -> "TRAY2"
            TrayChoice.TRAY_3 -> "TRAY3"; TrayChoice.TRAY_4 -> "TRAY4"; TrayChoice.BYPASS -> "MANUALFEED"
        }}\r\n")
        o.mediaType?.let { h.append("@PJL SET MEDIATYPE=${when (it) {
            MediaTypeChoice.PLAIN -> "PLAIN"; MediaTypeChoice.HEAVY -> "HEAVY"; MediaTypeChoice.CARDSTOCK -> "CARDSTOCK"
            MediaTypeChoice.GLOSSY -> "GLOSSY"; MediaTypeChoice.ENVELOPE -> "ENVELOPE"; MediaTypeChoice.LABELS -> "LABELS"
        }}\r\n") }
        if (o.staple) h.append("@PJL SET STAPLEOPTION=ONE\r\n")
        if (o.punch) h.append("@PJL SET PUNCH=ON\r\n")
        h.append("@PJL ENTER LANGUAGE=${language.pjl}\r\n")
        return h.toString().toByteArray(Charsets.ISO_8859_1)
    }

    fun footer(jobName: String = "UsbPrint"): ByteArray =
        "$UEL@PJL EOJ NAME=\"${jobName.take(20)}\"\r\n$UEL".toByteArray(Charsets.ISO_8859_1)

    fun wrap(o: PrintOptions, language: Language, payload: ByteArray, jobName: String = "UsbPrint"): ByteArray =
        header(o, language, jobName) + payload + footer(jobName)

    private fun paperCode(p: MediaSize) = when (p.keyword) {
        "iso_a6_105x148mm" -> "A6"; "iso_a5_148x210mm" -> "A5"; "iso_a4_210x297mm" -> "A4"; "iso_a3_297x420mm" -> "A3"
        "na_legal_8.5x14in" -> "LEGAL"; "na_letter_8.5x11in" -> "LETTER"; else -> null
    }

    /** Asks a bidirectional (protocol 2) printer for its status. Reply ends with a form feed. */
    fun statusQuery(): ByteArray = "$UEL@PJL INFO STATUS\r\n@PJL ECHO END\r\n$UEL".toByteArray(Charsets.ISO_8859_1)

    /** Parses `@PJL INFO STATUS` output into a coarse machine state (codes per PJL Technical Reference, best effort). */
    fun parseStatus(reply: String): MachineState {
        val code = Regex("CODE=(\\d+)").find(reply)?.groupValues?.get(1)?.toIntOrNull() ?: return MachineState.ERROR
        return when {
            code == 10001 || code in 10003..10006 -> MachineState.READY
            code == 10002 -> MachineState.OFFLINE
            code in 10010..10020 -> MachineState.BUSY
            code in 40000..40099 && code % 100 in listOf(21, 22, 23) -> MachineState.PAPER_JAM
            code in 40000..40099 && code % 100 in listOf(19, 20) -> MachineState.COVER_OPEN
            code in 41000..41099 -> MachineState.OUT_OF_PAPER
            code in 35000..35099 -> MachineState.LOW_TONER
            else -> MachineState.ERROR
        }
    }
}
