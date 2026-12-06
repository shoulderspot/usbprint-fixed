package com.usbprint.app

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.usbprint.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PreviewState(
    val bitmap: Bitmap?, val sheet: Int, val sheets: Int, val pages: Int,
    val scaleText: String, val overflow: Boolean, val landscape: Boolean, val error: String?
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val hub = (app as UsbPrintApp).hub
    private val importer = Importer(app)
    private val prep = DocumentPrep(app)
    private val loader = PageLoader()
    private val prefs = app.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE)
    private val thumbs = android.util.LruCache<String, Bitmap>(64)

    // ---- connection state mirrored from the hub (which outlives this screen)
    var devices by mutableStateOf<List<UsbPrinterManager.Candidate>>(emptyList())
    var session by mutableStateOf<PrinterSession?>(null)
    var caps by mutableStateOf<PrinterCaps?>(null)
    var status by mutableStateOf<PrinterStatus?>(null)
    var jobs by mutableStateOf<List<JobInfo>>(emptyList())
    private var hubBusy by mutableStateOf<String?>(null)
    private var localBusy by mutableStateOf<String?>(null)
    val busy: String? get() = localBusy ?: hubBusy
    var message by mutableStateOf<String?>(null)

    // ---- UI state
    var tab by mutableIntStateOf(0)
    var themeMode by mutableStateOf(prefs.getString("theme", "system") ?: "system") // system | light | dark
    var entries by mutableStateOf<List<PageEntry>>(emptyList())
    var settings by mutableStateOf(JobSettings())
    var editing by mutableStateOf<PageEntry?>(null)
    var preview by mutableStateOf<PreviewState?>(null)
    var previewSheet by mutableIntStateOf(0)
    var diagnostics by mutableStateOf("")
    var scans by mutableStateOf<List<ByteArray>>(emptyList())
    var scanSettings by mutableStateOf(ScanSettings())
    private var previewJob: Job? = null

    /** Capabilities of the connected printer, or generic defaults so options and preview work before connecting. */
    val capsOrDefault: PrinterCaps get() = caps ?: PrinterCaps.legacy("No printer connected").copy(numberUp = setOf(1, 2, 4, 6))

    private val listener: () -> Unit = { sync() }
    init { hub.addListener(listener); sync() }
    override fun onCleared() {
        previewJob?.cancel()
        loader.close()
        hub.removeListener(listener) // the connection stays open: it belongs to the app, not to this screen
    }

    private fun sync() {
        devices = hub.devices; session = hub.session; status = hub.status; jobs = hub.jobs; hubBusy = hub.busy
        if (caps !== hub.caps) { caps = hub.caps; refreshPreview() }
        hub.message?.let { message = it; hub.message = null }
    }

    fun toast(t: String?) { message = t }
    fun refreshDevices() = hub.refreshDevices()
    fun autoConnect() = hub.autoConnect()
    fun connect(c: UsbPrinterManager.Candidate) = hub.connect(c)
    fun disconnect() = hub.disconnect()
    fun inspectUsb() { diagnostics = DeviceInspector.dump(getApplication()) }

    fun cycleTheme() {
        themeMode = when (themeMode) { "system" -> "light"; "light" -> "dark"; else -> "system" }
        prefs.edit().putString("theme", themeMode).apply()
    }

    // --------------------------------------------------------------------------- pages

    fun addUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { localBusy = "Reading ${uris.size} file${if (uris.size > 1) "s" else ""}…" }
            val r = importer.import(uris)
            withContext(Dispatchers.Main) {
                entries = entries + r.entries
                localBusy = null
                message = when {
                    r.errors.isNotEmpty() -> r.errors.take(3).joinToString("\n") + if (r.errors.size > 3) "\n…and ${r.errors.size - 3} more" else ""
                    else -> "Added ${r.entries.size} page${if (r.entries.size == 1) "" else "s"}"
                }
                refreshPreview()
            }
        }
    }

    fun move(from: Int, to: Int, refresh: Boolean = true) { entries = ListMove.move(entries, from, to); if (refresh) refreshPreview() }
    fun remove(id: String) { entries = entries.filter { it.id != id }; refreshPreview() }
    fun duplicate(id: String) {
        val i = entries.indexOfFirst { it.id == id }; if (i < 0) return
        entries = entries.toMutableList().apply { add(i + 1, entries[i].copy(id = java.util.UUID.randomUUID().toString())) }
        refreshPreview()
    }
    fun clearPages() { entries = emptyList(); preview = null; previewSheet = 0 }
    fun update(e: PageEntry) { entries = entries.map { if (it.id == e.id) e else it }; refreshPreview() }

    suspend fun thumb(e: PageEntry): Bitmap? = withContext(Dispatchers.Default) {
        val key = "${e.id}|${e.crop}|${e.rotation}"
        thumbs.get(key) ?: runCatching {
            val (w, h) = loader.sizePt(e)
            val tw = if (w >= h) 140 else (140 * w / h).toInt().coerceAtLeast(40)
            val th = if (w >= h) (140 * h / w).toInt().coerceAtLeast(40) else 140
            loader.render(e, tw, th)
        }.getOrNull()?.also { thumbs.put(key, it) }
    }

    /** The page after rotation but before cropping, for the crop editor. */
    suspend fun editorBitmap(e: PageEntry, rotation: Int): Bitmap? = withContext(Dispatchers.Default) {
        runCatching {
            val probe = e.copy(crop = null, rotation = rotation)
            val (w, h) = loader.sizePt(probe)
            val k = 1400.0 / maxOf(w, h)
            loader.render(probe, (w * k).toInt().coerceAtLeast(1), (h * k).toInt().coerceAtLeast(1))
        }.getOrNull()
    }

    // ---------------------------------------------------------------- settings + preview

    fun updateSettings(block: (JobSettings) -> JobSettings) { settings = block(settings); refreshPreview() }
    fun updateOptions(block: (PrintOptions) -> PrintOptions) = updateSettings { it.copy(print = block(it.print)) }
    fun showSheet(i: Int) { previewSheet = i; refreshPreview() }

    /** Re-renders the sheet preview with exactly the settings that will be printed. Debounced so sliders stay smooth. */
    fun refreshPreview() {
        previewJob?.cancel()
        val all = entries; val js = settings; val shown = previewSheet
        if (all.isEmpty()) { preview = null; return }
        previewJob = viewModelScope.launch(Dispatchers.Default) {
            delay(120)
            val result = try {
                val sel = js.select(all)
                val o = js.print
                val n = if (o.numberUp in setOf(1, 2, 4, 6, 9, 16)) o.numberUp else 1
                val groups = sel.chunked(n)
                val idx = shown.coerceIn(0, groups.size - 1)
                val paper = o.paper ?: MediaSize.named("iso_a4_210x297mm")!!
                val rs = RenderSettings(o.scaling, o.customScalePercent, n, o.color != ColorChoice.FULL_COLOR, js.densityPercent, js.numbering)
                val sheet = SheetRenderer(loader).render(groups[idx], idx * n + 1, sel.size, paper.widthHundredthMm / 100.0, paper.heightHundredthMm / 100.0, 100, rs)
                val pct = sheet.placements.map { it.scalePercent }
                PreviewState(sheet.bitmap, idx, groups.size, sel.size,
                    if (pct.min() == pct.max()) "${pct.first()}%" else "${pct.min()}–${pct.max()}%", sheet.placements.any { it.overflows }, sheet.landscape, null)
            } catch (e: IllegalArgumentException) {
                PreviewState(null, 0, 0, 0, "", false, false, e.message)
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                PreviewState(null, 0, 0, 0, "", false, false, if (t is OutOfMemoryError) "Preview ran out of memory" else "Preview failed: ${t.message}")
            }
            withContext(Dispatchers.Main) { preview = result }
        }
    }

    // ---------------------------------------------------------------------------- print

    fun print() {
        val s = session ?: run { message = "Connect a printer first"; return }
        val c = caps ?: return
        val all = entries; val js = settings
        previewJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { localBusy = "Preparing pages…" }
            try {
                val p = prep.prepare(all, js, c) { d, t -> localBusy = "Rendering sheet ${minOf(d + 1, t)} of $t…" }
                withContext(Dispatchers.Main) { localBusy = "Sending to printer…" }
                val name = all.firstOrNull()?.source?.name ?: "Print job"
                val r = s.print(p.file, p.mime, p.options, name)
                val notes = (p.notes + r.warnings).joinToString("\n")
                withContext(Dispatchers.Main) { message = "Sent ${p.sheets} sheet${if (p.sheets == 1) "" else "s"}${r.jobId?.let { " (job #$it)" } ?: ""}." + if (notes.isNotEmpty()) "\n$notes" else "" }
                hub.refreshJobs()
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                val msg = if (t is OutOfMemoryError) "Not enough memory to prepare this job. Try Draft quality or fewer pages." else "Print failed: ${t.message}"
                withContext(Dispatchers.Main) { message = msg }
            } finally {
                withContext(Dispatchers.Main) { localBusy = null }
                refreshPreview()
            }
        }
    }

    fun testPrint() {
        val s = session ?: return
        val o = settings.print
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { localBusy = "Sending test page…" }
            try {
                val r = s.testPrint(getApplication<Application>().cacheDir, o)
                withContext(Dispatchers.Main) { message = "Test page sent." + if (r.warnings.isNotEmpty()) "\n" + r.warnings.joinToString("\n") else "" }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                val msg = if (t is OutOfMemoryError) "Not enough memory for test page." else "Test print failed: ${t.message}"
                withContext(Dispatchers.Main) { message = msg }
            } finally { withContext(Dispatchers.Main) { localBusy = null } }
        }
    }

    fun jobAction(id: Int, action: String) {
        val s = session ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try { when (action) { "cancel" -> s.cancelJob(id); "hold" -> s.holdJob(id); "release" -> s.releaseJob(id) }; hub.refreshJobs() }
            catch (e: Exception) { withContext(Dispatchers.Main) { message = "Job action failed: ${e.message}" } }
        }
    }

    fun scan() {
        val s = session ?: return
        val set = scanSettings
        viewModelScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) { localBusy = "Scanning…" }
            try { val pages = s.scan(set); withContext(Dispatchers.Main) { scans = scans + pages; message = "Scanned ${pages.size} page(s)" } }
            catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                val msg = if (t is OutOfMemoryError) "Not enough memory to hold scanned pages." else "Scan failed: ${t.message}"
                withContext(Dispatchers.Main) { message = msg }
            }
            finally { withContext(Dispatchers.Main) { localBusy = null } }
        }
    }
}
