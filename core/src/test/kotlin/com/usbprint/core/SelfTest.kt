package com.usbprint.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

private var passed = 0
private var failed = 0
private fun check(name: String, ok: Boolean, detail: String = "") {
    if (ok) { passed++; println("  PASS  $name") } else { failed++; println("  FAIL  $name  $detail") }
}
private fun <T> expectThrows(name: String, block: () -> T) {
    try { block(); check(name, false, "did not throw") } catch (e: Exception) { check(name, true) }
}

fun main(args: Array<String>) {
    val outDir = File(args.firstOrNull() ?: "/tmp/usbprint-test").also { it.mkdirs() }

    println("IPP codec")
    val msg = IppMessage(0x000B, 7, listOf(IppGroup(IppTag.OPERATION, mutableListOf(
        IppAttr("attributes-charset", IppValue.charset("utf-8")),
        IppAttr("media-col", IppValue.collection("media-size" to IppValue.collection("x-dimension" to IppValue.int(21000), "y-dimension" to IppValue.int(29700)), "media-source" to IppValue.keyword("by-pass-tray"))),
        IppAttr("page-ranges", mutableListOf(IppValue.range(1, 3), IppValue.range(5, 5))),
        IppAttr("printer-resolution", IppValue.resolution(600, 600)),
        IppAttr("flag", IppValue.bool(true))))))
    val back = IppCodec.decode(IppCodec.encode(msg))
    val og = back.group(IppTag.OPERATION)!!
    check("round-trip request id/code", back.requestId == 7 && back.code == 0x000B)
    check("nested collection survives", og["media-col"]!!.first!!.member("media-size")!!.member("y-dimension")!!.int() == 29700)
    check("1setOf range", og["page-ranges"]!!.values.map { it.range() } == listOf(1 to 3, 5 to 5))
    check("resolution + boolean", og["printer-resolution"]!!.first!!.resolution() == Triple(600, 600, 3) && og.bool("flag") == true)
    expectThrows("truncated message is rejected") { IppCodec.decode(IppCodec.encode(msg).copyOf(20)) }

    println("Connection, capabilities, status (fake Xerox over 64-byte USB packets)")
    val fake = FakePrinter(packet = 64)
    val ipp = IppClient(HttpOverPipe(fake))
    val caps = PrinterCaps.from(ipp.getPrinterAttributes())
    check("model name", caps.makeAndModel.startsWith("Xerox VersaLink"))
    check("chunked HTTP response decoded", caps.sources.size == 6 && caps.sides.size == 3)
    check("PDF + raster formats", caps.acceptsPdf && caps.acceptsPwgRaster)
    check("finishing: staple yes, punch no", caps.canStaple && !caps.canPunch)
    check("max copies 99, duplex, colour", caps.maxCopies == 99 && caps.canDuplex && caps.canColor)
    check("six standard sizes offered", caps.offeredSizes().map { it.label } == listOf("A6", "A5", "A4", "A3", "Legal", "Letter"))
    check("raster resolutions", caps.rasterResolutions == listOf(300 to 300, 600 to 600))
    val st0 = PrinterStatus.from(ipp.getPrinterAttributes())
    check("status READY", st0.state == MachineState.READY && st0.canPrint)
    check("toner supplies read", st0.supplies.size == 2 && st0.supplies[0].percent == 70)
    for ((reasons, expected) in listOf(
        listOf("media-jam-error") to MachineState.PAPER_JAM, listOf("media-empty-error") to MachineState.OUT_OF_PAPER,
        listOf("toner-low-warning") to MachineState.LOW_TONER, listOf("cover-open-error") to MachineState.COVER_OPEN,
        listOf("toner-empty-error") to MachineState.OUT_OF_TONER, listOf("offline-report") to MachineState.OFFLINE,
        listOf("media-jam-error", "toner-low-warning") to MachineState.PAPER_JAM)) {
        fake.reasons = reasons
        val s = PrinterStatus.from(ipp.getPrinterAttributes())
        check("status ${reasons.joinToString()} -> $expected", s.state == expected, "got ${s.state}")
    }
    fake.reasons = listOf("none"); fake.state = 4
    check("status BUSY while processing", PrinterStatus.from(ipp.getPrinterAttributes()).state == MachineState.BUSY)
    fake.state = 3

    println("Printing")
    val pdf = TestDocuments.pdf("Test page", listOf("Line one", "Special (chars) \\ ok"))
    File(outDir, "test.pdf").writeBytes(pdf)
    val o = PrintOptions(copies = 3, collate = false, paper = MediaSize.named("iso_a4_210x297mm"), tray = TrayChoice.BYPASS, mediaType = MediaTypeChoice.CARDSTOCK,
        color = ColorChoice.GRAYSCALE, sides = Sides.LONG_EDGE, staple = true, punch = true, numberUp = 4, quality = Quality.HIGH,
        pageRanges = listOf(1..2, 4..4), scaling = ScalingChoice.CUSTOM, customScalePercent = 80)
    val fmt = PrintMapper.chooseFormat(caps, true)!!
    check("PDF is sent as PDF when accepted", fmt == "application/pdf")
    val attrs = PrintMapper.build(o, caps, fmt)
    val names = attrs.jobAttrs.map { it.name }
    check("warnings mention punch + custom scale", attrs.warnings.any { it.contains("punch", true) } && attrs.warnings.any { it.contains("80%") }, attrs.warnings.toString())
    check("no staple warning, punch not sent", attrs.warnings.none { it.contains("Stapling") } && attrs.jobAttrs.first { it.name == "finishings" }.values.map { it.int() } == listOf(4))
    val job = ipp.printJob(pdf, "Test", attrs)
    check("job accepted with id", job.id == 1 && job.state == JobState.PROCESSING)
    val (jobAttrs, doc) = fake.receivedJobs.single()
    check("document bytes arrived intact", doc.contentEquals(pdf))
    val mc = jobAttrs["media-col"]!!.first!!
    check("bypass tray resolved to by-pass-tray", mc.member("media-source")!!.str() == "by-pass-tray")
    check("cardstock media type + A4 size", mc.member("media-type")!!.str() == "cardstock" && mc.member("media-size")!!.member("x-dimension")!!.int() == 21000)
    check("sides/color/quality/number-up/copies", jobAttrs.string("sides") == "two-sided-long-edge" && jobAttrs.string("print-color-mode") == "monochrome" &&
        jobAttrs.int("print-quality") == 5 && jobAttrs.int("number-up") == 4 && jobAttrs.int("copies") == 3)
    check("uncollated copies", jobAttrs.string("multiple-document-handling") == "separate-documents-uncollated-copies")
    check("page ranges 1-2,4", jobAttrs["page-ranges"]!!.values.map { it.range() } == listOf(1 to 2, 4 to 4))
    check("scaling none for custom", jobAttrs.string("print-scaling") == "none")

    val big = ByteArray(300_000) { (it * 7).toByte() }
    ipp.printJob(ByteArrayInputStream(big), null, "stream", PrintMapper.build(PrintOptions(), caps, "application/pdf"))
    check("unknown-length job uses chunked upload", fake.sawChunkedRequest && fake.receivedJobs.last().second.contentEquals(big))

    val rawBad = PrintMapper.build(PrintOptions(tray = TrayChoice.TRAY_3, mediaType = MediaTypeChoice.LABELS), caps.copy(sources = listOf("auto", "tray-1"), types = listOf("stationery")), "application/pdf")
    check("unsupported tray/type are dropped with warnings, not sent", rawBad.warnings.size == 2 && rawBad.jobAttrs.none { it.name == "media-col" })
    val noMc = PrintMapper.build(PrintOptions(tray = TrayChoice.BYPASS, paper = MediaSize.named("iso_a4_210x297mm")), caps.copy(supportsMediaCol = false), "application/pdf")
    check("without media-col falls back to media keyword", noMc.jobAttrs.any { it.name == "media" } && noMc.warnings.any { it.contains("media-col") })
    expectThrows("printer rejection surfaces as IppException") { ipp.printJob(pdf, "x", JobAttributes("text/x-unknown", emptyList(), emptyList(), emptyList())) }

    println("Queue control")
    val jobs = ipp.getJobs()
    check("Get-Jobs lists active jobs", jobs.size == 2 && jobs.all { it.state.isActive })
    ipp.holdJob(2); check("hold job", ipp.getJobs().none { it.id == 2 } || ipp.getJobs().first { it.id == 2 }.state == JobState.HELD)
    ipp.cancelJob(1); check("cancel job", ipp.getJobs().none { it.id == 1 })
    expectThrows("cancel unknown job fails") { ipp.cancelJob(99) }

    println("Fallback formats")
    val rasterOnly = caps.copy(formats = setOf("image/pwg-raster"))
    check("raster-only printer gets raster", PrintMapper.chooseFormat(rasterOnly, true) == "image/pwg-raster")
    check("PS-only printer gets PostScript", PrintMapper.chooseFormat(caps.copy(formats = setOf("application/postscript")), true) == "application/postscript")
    check("nothing usable -> null", PrintMapper.chooseFormat(caps.copy(formats = setOf("image/jpeg")), true) == null)
    val ras = TestDocuments.pwgTestPage(600, 800, 100, gray = false)
    val pages = PwgRaster.decode(ByteArrayInputStream(ras))
    check("PWG raster round-trip (RGB) size", pages.size == 1 && pages[0].width == 600 && pages[0].height == 800 && pages[0].pixels.size == 600 * 800 * 3)
    val bw = PwgRaster.decode(ByteArrayInputStream(TestDocuments.pwgTestPage(333, 123, 300, gray = true)))[0]
    check("PWG raster round-trip (gray, odd size)", bw.gray && bw.width == 333 && bw.height == 123)
    // exact pixel check on noisy + flat content
    val spec = PwgRaster.PageSpec(500, 40, 300, 300, true)
    val rnd = java.util.Random(1)
    val rows = (0 until 40).map { y -> ByteArray(500) { x -> if (y < 10) 255.toByte() else if (y < 20) (x / 3).toByte() else rnd.nextInt(256).toByte() } }
    val bo = ByteArrayOutputStream(); PwgRaster.start(bo); PwgRaster.writePage(bo, spec) { rows[it] }
    val dec = PwgRaster.decode(ByteArrayInputStream(bo.toByteArray()))[0]
    check("PWG raster is lossless (flat, gradient, noise rows)", dec.pixels.contentEquals(rows.reduce { a, b -> a + b }))
    check("PWG page header is 1796 bytes", PwgRaster.header(spec).size == 1796)
    File(outDir, "test.pwg").writeBytes(ras)

    println("Raw USB / PJL")
    val pjl = String(Pjl.wrap(PrintOptions(copies = 2, tray = TrayChoice.BYPASS, mediaType = MediaTypeChoice.CARDSTOCK, sides = Sides.SHORT_EDGE, paper = MediaSize.named("iso_a3_297x420mm")), Pjl.Language.PCL, TestDocuments.pcl("Hi", listOf("x"))), Charsets.ISO_8859_1)
    check("PJL has tray, media type, duplex, paper, language", pjl.contains("MEDIASOURCE=MANUALFEED") && pjl.contains("MEDIATYPE=CARDSTOCK") && pjl.contains("BINDING=SHORTEDGE") && pjl.contains("PAPER=A3") && pjl.contains("ENTER LANGUAGE=PCL"))
    check("PJL ends with UEL", pjl.endsWith("\u001B%-12345X"))
    check("PJL status codes", Pjl.parseStatus("CODE=10001") == MachineState.READY && Pjl.parseStatus("CODE=40022") == MachineState.PAPER_JAM && Pjl.parseStatus("CODE=41002") == MachineState.OUT_OF_PAPER)

    println("Scanning (eSCL)")
    val esc = EsclClient(HttpOverPipe(FakePrinter(packet = 512).also { /* separate device */ }.let { fake }))
    check("scanner capabilities", esc.capabilities().contains("ScannerCapabilities"))
    val pagesScanned = esc.scan(ScanSettings(source = ScanSource.FEEDER))
    check("feeder scan returns 2 pages of 200 KB, 404 ends the job", pagesScanned.size == 2 && pagesScanned.all { it.size == 200_000 })
    check("scan XML has A4 at 300 dpi", esc.settingsXml(ScanSettings()).contains("<pwg:Width>2480</pwg:Width>") && esc.settingsXml(ScanSettings()).contains("<pwg:Height>3508</pwg:Height>"))

    println("N-up layout")
    val cells = Nup.cells(4, 595.0, 842.0, margin = 20.0, gap = 10.0)
    check("4-up has 4 cells inside the margins", cells.size == 4 && cells.all { it.x >= 20 && it.y >= 20 && it.x + it.width <= 575.01 && it.y + it.height <= 822.01 })
    check("6-up portrait is 2x3, landscape 3x2", Nup.grid(6, false) == (2 to 3) && Nup.grid(6, true) == (3 to 2))
    val (scale, ox, _) = Nup.fit(595.0, 842.0, cells[0]); check("page scaled down to fit cell", scale < 0.5 && ox >= cells[0].x)

    println("Page range parsing")
    check("1-3, 5, 8-10", PageRanges.parse("1-3, 5, 8-10") == listOf(1..3, 5..5, 8..10))
    check("blank = all", PageRanges.parse("  ").isEmpty())
    expectThrows("reversed range rejected") { PageRanges.parse("5-2") }
    expectThrows("garbage rejected") { PageRanges.parse("1-3, x") }
    expectThrows("zero rejected") { PageRanges.parse("0-2") }

    println("Test documents")
    check("PDF structure", String(pdf, Charsets.ISO_8859_1).let { it.startsWith("%PDF-1.4") && it.contains("startxref") && it.trimEnd().endsWith("%%EOF") })
    File(outDir, "test.ps").writeBytes(TestDocuments.postscript("Test", listOf("a")))

    println("\n$passed passed, $failed failed")
    if (failed > 0) System.exit(1)
}
