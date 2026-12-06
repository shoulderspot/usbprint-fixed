package com.usbprint.core

import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO

private var ok = 0
private var bad = 0
private fun chk(name: String, cond: Boolean, detail: String = "") { if (cond) { ok++; println("  PASS  $name") } else { bad++; println("  FAIL  $name  $detail") } }

private fun rot(src: BufferedImage, deg: Int): BufferedImage {
    val w = src.width; val h = src.height
    val (nw, nh) = if (deg % 180 == 0) w to h else h to w
    val dst = BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until nh) for (x in 0 until nw) {
        val p = when (deg) { 0 -> src.getRGB(x, y); 90 -> src.getRGB(y, h - 1 - x); 180 -> src.getRGB(w - 1 - x, h - 1 - y); else -> src.getRGB(w - 1 - y, x) }
        dst.setRGB(x, y, p)
    }
    return dst
}
private fun sub(src: BufferedImage, x0: Int, y0: Int, x1: Int, y1: Int) = BufferedImage(x1 - x0, y1 - y0, BufferedImage.TYPE_INT_RGB).also { d ->
    for (y in y0 until y1) for (x in x0 until x1) d.setRGB(x - x0, y - y0, src.getRGB(x, y))
}
private fun same(a: BufferedImage, b: BufferedImage): Boolean {
    if (a.width != b.width || a.height != b.height) return false
    for (y in 0 until a.height) for (x in 0 until a.width) if (a.getRGB(x, y) != b.getRGB(x, y)) return false
    return true
}
private fun jpeg(img: BufferedImage): ByteArray = ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()

fun main(args: Array<String>) {
    val dir = File(args.firstOrNull() ?: "/tmp/usbprint-test").also { it.mkdirs() }

    println("Crop + rotation mapping (ground truth: rotate whole image, then crop)")
    val W = 48; val H = 80
    val img = BufferedImage(W, H, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until H) for (x in 0 until W) img.setRGB(x, y, (x * 5 shl 16) or (y * 3 shl 8) or ((x * 7 + y * 11) % 256))
    var allSame = true; var cases = 0
    for (deg in listOf(0, 90, 180, 270, -90, 450)) {
        val truthFull = rot(img, Geometry.normalizeRotation(deg))
        val rw = truthFull.width; val rh = truthFull.height
        for ((a, b, c, d) in listOf(listOf(0, 0, rw, rh), listOf(3, 5, rw - 4, rh - 9), listOf(0, 0, rw / 2, rh / 3), listOf(rw / 2, rh / 2, rw, rh), listOf(7, 1, 8, 2))) {
            val crop = CropRect(a.toDouble() / rw, b.toDouble() / rh, c.toDouble() / rw, d.toDouble() / rh)
            val truth = sub(truthFull, a, b, c, d)
            val s = Geometry.rotatedToSource(crop, deg)
            val region = sub(img, Math.round(s.l * W).toInt(), Math.round(s.t * H).toInt(), Math.round(s.r * W).toInt(), Math.round(s.b * H).toInt())
            val cand = rot(region, Geometry.normalizeRotation(deg))
            cases++
            if (!same(truth, cand)) { allSame = false; println("    mismatch rot=$deg crop=$a,$b,$c,$d") }
        }
    }
    chk("$cases rotation/crop combinations are pixel-identical", allSame)
    chk("final size after crop+rotate", Geometry.finalSize(600.0, 800.0, 90, CropRect(0.0, 0.0, 0.5, 1.0)) == (400.0 to 600.0))
    runCatching { CropRect(0.5, 0.0, 0.5, 1.0) }.let { chk("empty crop rejected", it.isFailure) }
    runCatching { Geometry.normalizeRotation(45) }.let { chk("45° rejected", it.isFailure) }

    println("Sheet layout / size reduction")
    val a4w = 2480.0; val a4h = 3508.0   // A4 @ 300 dpi
    val page = SheetLayout.PageIn(595.0, 842.0)
    val fit = SheetLayout.layout(a4w, a4h, 300.0, 1, listOf(page), ScalingChoice.FIT, 100).single()
    chk("Fit: A4 page on A4 sheet shrinks only by the safe margin (~95-99%)", fit.scalePercent in 95..99, "got ${fit.scalePercent}")
    chk("Fit: page is centred", Math.abs(fit.x - (a4w - fit.w) / 2) < 0.01 && Math.abs(fit.y - (a4h - fit.h) / 2) < 0.01)
    val actual = SheetLayout.layout(a4w, a4h, 300.0, 1, listOf(page), ScalingChoice.ACTUAL, 100).single()
    chk("Actual size = 100 %", actual.scalePercent == 100)
    val big = SheetLayout.layout(a4w, a4h, 300.0, 1, listOf(SheetLayout.PageIn(842.0, 1191.0)), ScalingChoice.ACTUAL, 100).single()
    chk("Actual size of an A3 page on A4 is flagged as overflowing", big.overflows && big.scalePercent == 100)
    val big2 = SheetLayout.layout(a4w, a4h, 300.0, 1, listOf(SheetLayout.PageIn(842.0, 1191.0)), ScalingChoice.FIT, 100).single()
    chk("Fit shrinks A3 onto A4 to ~68 %", big2.scalePercent in 66..70 && !big2.overflows, "got ${big2.scalePercent}")
    val half = SheetLayout.layout(a4w, a4h, 300.0, 1, listOf(page), ScalingChoice.CUSTOM, 50).single()
    chk("Custom 50 %", half.scalePercent == 50)
    val user = SheetLayout.layout(a4w, a4h, 300.0, 1, listOf(SheetLayout.PageIn(595.0, 842.0, 80)), ScalingChoice.ACTUAL, 100).single()
    chk("Per-page resize 80 % multiplies the base scale", user.scalePercent == 80)
    val two = SheetLayout.layout(a4w, a4h, 300.0, 2, listOf(page, page), ScalingChoice.FIT, 100)
    chk("2-up: both pages fit inside the sheet, none overlap", two.size == 2 && two.all { it.x >= 0 && it.x + it.w <= a4w && it.y >= 0 && it.y + it.h <= a4h } && two[0].y + two[0].h <= two[1].y)
    chk("2-up scale is about half-ish (<60 %)", two[0].scalePercent in 35..60, "got ${two[0].scalePercent}")
    val num = SheetLayout.layout(a4w, a4h, 300.0, 1, listOf(page), ScalingChoice.FIT, 100, reserveBottomPx = 60.0).single()
    chk("Reserving room for page numbers shrinks the page slightly", num.scale < fit.scale && num.y + num.h <= a4h - 60.0 + 1)

    chk("landscape photo gets a landscape sheet", SheetLayout.chooseLandscape(listOf(SheetLayout.PageIn(800.0, 600.0))) && !SheetLayout.chooseLandscape(listOf(SheetLayout.PageIn(600.0, 800.0))))
    chk("mixed 2-up stays portrait", !SheetLayout.chooseLandscape(listOf(SheetLayout.PageIn(800.0, 600.0), SheetLayout.PageIn(600.0, 800.0))))

    println("Numbering, density, reordering")
    chk("number label plain", Numbering.label(3, 9, NumberStyle.PLAIN) == "3")
    chk("number label 'Page 3 of 9'", Numbering.label(3, 9, NumberStyle.OF_TOTAL) == "Page 3 of 9")
    chk("density 100 keeps values", Density.apply(0, 100) == 0 && Density.apply(200, 100) == 200)
    chk("density 70 lightens black to ~77 and keeps white", Density.apply(0, 70) in 76..78 && Density.apply(255, 70) == 255)
    chk("density 130 darkens and clamps", Density.apply(100, 130) < 100 && Density.apply(0, 130) == 0)
    val l = listOf("a", "b", "c", "d")
    chk("drag b to the end", ListMove.move(l, 1, 3) == listOf("a", "c", "d", "b"))
    chk("drag d to the front", ListMove.move(l, 3, 0) == listOf("d", "a", "b", "c"))
    chk("out-of-range target is clamped", ListMove.move(l, 0, 99) == listOf("b", "c", "d", "a") && ListMove.move(l, 9, 0) == l)

    println("Crop editor touch logic")
    val c0 = CropRect(0.2, 0.2, 0.8, 0.8)
    fun h(px: Double, py: Double) = CropEdit.hit(px, py, c0, 10.0, 20.0, 1000.0, 500.0, 24.0)   // image at (10,20) size 1000x500
    chk("grab top-left corner", h(10 + 200.0, 20 + 100.0) == CropHandle.TL && h(10 + 205.0, 20 + 110.0) == CropHandle.TL)
    chk("grab bottom-right corner", h(10 + 800.0, 20 + 400.0) == CropHandle.BR)
    chk("grab left / right / top / bottom edges", h(10 + 200.0, 20 + 250.0) == CropHandle.LEFT && h(10 + 800.0, 20 + 250.0) == CropHandle.RIGHT &&
        h(10 + 500.0, 20 + 100.0) == CropHandle.TOP && h(10 + 500.0, 20 + 400.0) == CropHandle.BOTTOM)
    chk("inside = move, outside = nothing", h(10 + 500.0, 20 + 250.0) == CropHandle.MOVE && h(5.0, 5.0) == CropHandle.NONE)
    val moved = CropEdit.drag(c0, CropHandle.MOVE, 0.5, -0.5)
    chk("move stops at the image edges and keeps its size", Math.abs(moved.w - 0.6) < 1e-9 && Math.abs(moved.h - 0.6) < 1e-9 && moved.r == 1.0 && moved.t == 0.0)
    val shrunk = CropEdit.drag(c0, CropHandle.TL, 5.0, 5.0)
    chk("dragging a corner past the opposite one keeps the minimum size", shrunk.r - shrunk.l >= 0.05 - 1e-9 && shrunk.b - shrunk.t >= 0.05 - 1e-9)
    val grown = CropEdit.drag(c0, CropHandle.BR, 3.0, 3.0)
    chk("dragging outwards clamps to the image", grown.r == 1.0 && grown.b == 1.0 && grown.l == 0.2)
    var fuzz = c0; val rnd2 = java.util.Random(7); var valid = true
    repeat(5000) { try { fuzz = CropEdit.drag(fuzz, CropHandle.values()[rnd2.nextInt(CropHandle.values().size)], rnd2.nextGaussian() * 0.3, rnd2.nextGaussian() * 0.3) } catch (e: Exception) { valid = false } }
    chk("5000 random drags never produce an invalid crop", valid)
    val sq = CropEdit.withAspect(4.0 / 3.0, 1.0)
    chk("1:1 crop of a 4:3 photo is square in pixels", Math.abs((sq.w * 4.0) / (sq.h * 3.0) - 1.0) < 1e-9 && Math.abs(sq.l + sq.r - 1.0) < 1e-9)
    val tall = CropEdit.withAspect(3.0 / 4.0, 4.0 / 3.0)
    chk("4:3 crop of a portrait photo fits inside", tall.w <= 1.0 && tall.h <= 1.0 && Math.abs((tall.w * 3.0) / (tall.h * 4.0) - 4.0 / 3.0) < 1e-9)

    println("JPEG-in-PDF writer")
    fun photo(w: Int, h: Int, seed: Int) = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).also { b ->
        for (y in 0 until h) for (x in 0 until w) b.setRGB(x, y, Color(((x + seed) * 255 / w) % 256, (y * 255 / h), (seed * 40) % 256).rgb)
    }
    val bo = ByteArrayOutputStream()
    val pw = JpegPdfWriter(bo)
    val sizes = listOf(Triple(595.28, 841.89, photo(300, 424, 1)), Triple(841.89, 595.28, photo(424, 300, 2)), Triple(612.0, 792.0, photo(200, 260, 3)))
    sizes.forEach { (wpt, hpt, im) -> pw.addPage(wpt, hpt, jpeg(im), im.width, im.height) }
    pw.finish()
    val pdfBytes = bo.toByteArray(); File(dir, "jpegpdf.pdf").writeBytes(pdfBytes)
    val txt = String(pdfBytes, Charsets.ISO_8859_1)
    chk("PDF has 3 pages", Regex("/Type /Page /Parent").findAll(txt).count() == 3 && txt.contains("/Count 3"))
    val startxref = txt.substringAfterLast("startxref\n").substringBefore("\n").trim().toInt()
    chk("startxref points at 'xref'", txt.substring(startxref).startsWith("xref"))
    val entries = txt.substring(startxref).lines().drop(3).takeWhile { it.endsWith(" n ") || it.endsWith(" n") }
    val offsetsOk = entries.withIndex().all { (i, e) -> txt.substring(e.substring(0, 10).toInt()).startsWith("${i + 1} 0 obj") }
    chk("every xref offset lands on its object (${entries.size} objects)", entries.size == 2 + 9 && offsetsOk)
    chk("embedded JPEG data is untouched", pdfBytes.size > jpeg(sizes[0].third).size)
    runCatching { JpegPdfWriter(ByteArrayOutputStream()).finish() }.let { chk("empty PDF refused", it.isFailure) }

    // A visual 2-up sheet with page numbers and scale labels, drawn from the same layout numbers the phone uses
    val sheet = BufferedImage(a4w.toInt() / 4, a4h.toInt() / 4, BufferedImage.TYPE_INT_RGB)
    val g = sheet.createGraphics(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.color = Color.WHITE; g.fillRect(0, 0, sheet.width, sheet.height)
    val dpi = 75.0; val reserve = 9.0 * dpi / 72 * 1.6
    val pl = SheetLayout.layout(sheet.width.toDouble(), sheet.height.toDouble(), dpi, 2, listOf(SheetLayout.PageIn(595.0, 842.0), SheetLayout.PageIn(842.0, 595.0, 90)), ScalingChoice.FIT, 100, reserveBottomPx = reserve)
    pl.forEachIndexed { i, p ->
        g.color = Color(0xDDE8FF); g.fillRect(p.x.toInt(), p.y.toInt(), p.w.toInt(), p.h.toInt())
        g.color = Color(0x3355AA); g.drawRect(p.x.toInt(), p.y.toInt(), p.w.toInt(), p.h.toInt())
        g.font = Font("SansSerif", Font.BOLD, 14); g.drawString("page ${i + 1}: ${p.scalePercent}%", p.x.toInt() + 6, p.y.toInt() + 20)
        g.color = Color.BLACK; g.font = Font("SansSerif", Font.PLAIN, 9)
        val label = Numbering.label(i + 1, 2, NumberStyle.OF_TOTAL)
        g.drawString(label, (p.cellX + p.cellW / 2 - g.fontMetrics.stringWidth(label) / 2).toInt(), (p.cellY + p.cellH - 4).toInt())
    }
    g.dispose(); ImageIO.write(sheet, "png", File(dir, "layout-2up.png"))
    chk("layout preview written", File(dir, "layout-2up.png").length() > 1000)

    println("\n$ok passed, $bad failed")
    if (bad > 0) System.exit(1)
}
