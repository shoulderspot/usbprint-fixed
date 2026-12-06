package com.usbprint.app

import android.graphics.Bitmap
import com.usbprint.core.Quality

/**
 * Calculates a safe rendering resolution, bitmap format, and full-page pixel cap
 * based on the device's available JVM heap and the job's sheet count.
 */
object MemoryBudget {
    data class Plan(
        val dpi: Int,
        val config: Bitmap.Config,
        val maxFullPagePx: Int,
        val note: String?
    )

    private const val LARGE_JOB_SHEETS = 25
    private const val HUGE_JOB_SHEETS = 60

    fun plan(requestedQuality: Quality, sheetCount: Int, acceptsPdf: Boolean, rasterResolutions: List<Pair<Int, Int>>): Plan {
        val rt = Runtime.getRuntime()
        val usedBytes = rt.totalMemory() - rt.freeMemory()
        val availMb = ((rt.maxMemory() - usedBytes).coerceAtLeast(0L) / (1024L * 1024L)).toInt()

        val wantedDpi = if (requestedQuality == Quality.DRAFT) 150 else 300
        var targetDpi = wantedDpi
        var config = Bitmap.Config.ARGB_8888
        var maxFullPagePx = 4096
        var steppedDownReason: String? = null

        if (sheetCount >= HUGE_JOB_SHEETS || availMb < 64) {
            targetDpi = minOf(targetDpi, 150)
            config = Bitmap.Config.RGB_565
            maxFullPagePx = 2400
            if (wantedDpi > targetDpi) {
                steppedDownReason = "Automatically reduced to Standard quality ($targetDpi dpi) for this large $sheetCount-sheet job to prevent out-of-memory errors."
            }
        } else if (sheetCount >= LARGE_JOB_SHEETS || availMb < 110) {
            targetDpi = minOf(targetDpi, 200)
            config = Bitmap.Config.RGB_565
            maxFullPagePx = 3072
            if (wantedDpi > targetDpi) {
                steppedDownReason = "Automatically reduced to Standard quality ($targetDpi dpi) for this $sheetCount-sheet job to keep memory usage safe."
            }
        }

        val finalDpi = if (acceptsPdf || rasterResolutions.isEmpty()) {
            targetDpi
        } else {
            rasterResolutions.map { it.first }
                .filter { it <= targetDpi }
                .maxOrNull()
                ?: rasterResolutions.minOf { it.first }
        }

        return Plan(finalDpi, config, maxFullPagePx, steppedDownReason)
    }
}
