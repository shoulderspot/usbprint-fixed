package com.usbprint.core

import java.io.IOException

enum class ScanSource(val escl: String) { PLATEN("Platen"), FEEDER("Feeder") }
enum class ScanColor(val escl: String) { COLOR("RGB24"), GRAY("Grayscale8"), MONO("BlackAndWhite1") }

data class ScanSettings(
    val source: ScanSource = ScanSource.PLATEN,
    val color: ScanColor = ScanColor.COLOR,
    val dpi: Int = 300,
    val widthMm: Double = 210.0,
    val heightMm: Double = 297.0,
    val format: String = "image/jpeg"
)

/**
 * eSCL ("AirScan") scanning over the same HTTP-over-USB channel IPP-USB uses.
 * Only works if the machine advertises eSCL on its IPP-USB interface; proprietary Xerox scan protocols are not supported.
 */
class EsclClient(private val http: HttpOverPipe, private val root: String = "/eSCL") {
    fun capabilities(): String {
        val r = http.request("GET", "$root/ScannerCapabilities")
        if (r.status != 200) throw IOException("Scanner not available (HTTP ${r.status}). This machine may not support scanning over USB.")
        return String(r.body, Charsets.UTF_8)
    }

    fun status(): String = String(http.request("GET", "$root/ScannerStatus").body, Charsets.UTF_8)

    fun settingsXml(s: ScanSettings): String {
        val w = Math.round(s.widthMm / 25.4 * 300).toInt(); val h = Math.round(s.heightMm / 25.4 * 300).toInt()
        return """<?xml version="1.0" encoding="UTF-8"?>
<scan:ScanSettings xmlns:pwg="http://www.pwg.org/schemas/2010/12/sm" xmlns:scan="http://schemas.hp.com/imaging/escl/2011/05/03">
<pwg:Version>2.0</pwg:Version>
<pwg:ScanRegions><pwg:ScanRegion><pwg:ContentRegionUnits>escl:ThreeHundredthsOfInches</pwg:ContentRegionUnits><pwg:XOffset>0</pwg:XOffset><pwg:YOffset>0</pwg:YOffset><pwg:Width>$w</pwg:Width><pwg:Height>$h</pwg:Height></pwg:ScanRegion></pwg:ScanRegions>
<pwg:InputSource>${s.source.escl}</pwg:InputSource>
<scan:ColorMode>${s.color.escl}</scan:ColorMode>
<scan:XResolution>${s.dpi}</scan:XResolution><scan:YResolution>${s.dpi}</scan:YResolution>
<pwg:DocumentFormat>${s.format}</pwg:DocumentFormat>
</scan:ScanSettings>"""
    }

    /** Starts a scan and returns every page (the feeder yields several). */
    fun scan(s: ScanSettings, maxPages: Int = 100): List<ByteArray> {
        val start = http.request("POST", "$root/ScanJobs", mapOf("Content-Type" to "text/xml"), settingsXml(s).toByteArray())
        if (start.status != 201) throw IOException("Scanner refused the job (HTTP ${start.status})")
        val loc = start.header("location") ?: throw IOException("Scanner did not return a job location")
        val jobPath = if (loc.startsWith("http")) "/" + loc.substringAfter("://").substringAfter('/') else loc
        val pages = ArrayList<ByteArray>()
        try {
            while (pages.size < maxPages) {
                val r = http.request("GET", "$jobPath/NextDocument")
                if (r.status == 404 || r.status == 503 && pages.isNotEmpty()) break // no more pages
                if (r.status == 503) { Thread.sleep(500); continue } // scanner busy: still warming up
                if (r.status != 200) throw IOException("Scan failed (HTTP ${r.status})")
                pages += r.body
                if (s.source == ScanSource.PLATEN) break
            }
        } catch (e: Exception) {
            runCatching { http.request("DELETE", jobPath) }
            throw e
        }
        return pages
    }
}
