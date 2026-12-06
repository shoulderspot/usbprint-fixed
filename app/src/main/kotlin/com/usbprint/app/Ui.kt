package com.usbprint.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.usbprint.core.*
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScreen(vm: MainViewModel, dark: Boolean, onPickPhotos: () -> Unit, onPickFiles: () -> Unit, onSaveScan: (ByteArray) -> Unit) {
    val labels = listOf("Printer", "Pages", "Print", "Jobs")
    val icons = listOf(Icons.Default.Settings, Icons.Default.Check, Icons.Default.Info, Icons.Default.Search)
    val snack = remember { SnackbarHostState() }
    vm.message?.let { m -> LaunchedEffect(m) { snack.showSnackbar(m); vm.toast(null) } }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("USB Copier Print") }, actions = {
                TextButton(onClick = { vm.cycleTheme() }) { Text(when (vm.themeMode) { "light" -> "Light"; "dark" -> "Dark"; else -> "Auto" } + " theme") }
            })
        },
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            NavigationBar {
                labels.forEachIndexed { i, l ->
                    NavigationBarItem(selected = vm.tab == i, onClick = { vm.tab = i }, icon = { Icon(icons[i], l) },
                        label = { Text(if (i == 1 && vm.entries.isNotEmpty()) "Pages (${vm.entries.size})" else l) })
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (vm.tab) {
                0 -> PrinterTab(vm)
                1 -> PagesTab(vm, onPickPhotos, onPickFiles)
                2 -> PrintTab(vm)
                else -> JobsTab(vm, onSaveScan)
            }
            vm.busy?.let {
                Surface(Modifier.fillMaxSize(), color = Color(0x99000000)) {
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color.White); Spacer(Modifier.height(12.dp)); Text(it, color = Color.White)
                    }
                }
            }
        }
    }
    vm.editing?.let { EditDialog(vm, it) }
}

@Composable private fun Page(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)

@Composable private fun SectionTitle(t: String) = Text(t, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable private fun <T> Choice(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Column { Text(label, style = MaterialTheme.typography.labelMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (v, l) -> FilterChip(selected = v == selected, onClick = { onSelect(v) }, label = { Text(l) }) }
        }
    }
}

@Composable private fun isDark() = MaterialTheme.colorScheme.background.luminance() < 0.5f

// ============================================================================ Printer tab

@Composable private fun PrinterTab(vm: MainViewModel) = Page {
    val s = vm.session
    if (s == null) {
        SectionTitle("Detected USB printers")
        if (vm.devices.isEmpty()) Card { Column(Modifier.padding(16.dp)) {
            Text("No printer found", style = MaterialTheme.typography.titleMedium)
            Text("1. Plug a USB-OTG adapter into the phone.\n2. Connect it to the copier's square USB-B port with a USB-A→B cable.\n3. Switch the copier on and wait until it is ready.\n\nMany copiers only have a USB-A socket for memory sticks; that socket cannot receive print jobs from a phone.", fontSize = 13.sp)
        } }
        vm.devices.forEach { c ->
            Card { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(c.title + if (c.isXerox) "  ·  Xerox" else "", style = MaterialTheme.typography.titleMedium)
                Text("${c.protocolLabel}   ·   %04x:%04x".format(c.device.vendorId, c.device.productId), fontSize = 12.sp)
                if (c.protocol != 4) Text("No IPP over USB: raw printing only, status and scanning are limited.", fontSize = 12.sp)
                Button(onClick = { vm.connect(c) }) { Text("Connect") }
            } }
        }
        OutlinedButton(onClick = { vm.refreshDevices() }) { Text("Search again") }
    } else {
        val caps = vm.caps
        Card { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(caps?.makeAndModel ?: s.candidate.title, style = MaterialTheme.typography.titleMedium)
            Text(s.candidate.protocolLabel + " · stays connected while the app is in the background and reconnects automatically at start", fontSize = 12.sp)
            vm.status?.let { st ->
                Text(statusLabel(st.state), style = MaterialTheme.typography.titleLarge, color = statusColor(st.state, isDark()))
                st.conditions.filter { it != st.state }.forEach { Text("• " + statusLabel(it), fontSize = 13.sp) }
                if (st.message.isNotBlank()) Text(st.message, fontSize = 12.sp)
                st.supplies.forEach { sp ->
                    Text("${sp.name}: ${sp.percent}%", fontSize = 12.sp)
                    LinearProgressIndicator(progress = { sp.percent / 100f }, Modifier.fillMaxWidth(), color = if (sp.isLow) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                }
            }
        } }
        if (caps != null) Card { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SectionTitle("What this printer supports")
            Text("Formats: " + caps.formats.joinToString { it.substringAfter('/') }, fontSize = 12.sp)
            Text("Trays: " + caps.sources.joinToString(), fontSize = 12.sp)
            Text("Media types: " + caps.types.joinToString(), fontSize = 12.sp)
            Text("Two-sided: ${caps.canDuplex}   Colour: ${caps.canColor}   Staple: ${caps.canStaple}   Punch: ${caps.canPunch}", fontSize = 12.sp)
        } }
        Button(onClick = { vm.testPrint() }, enabled = vm.status?.canPrint != false) { Text("Print a test page") }
        OutlinedButton(onClick = { vm.disconnect() }) { Text("Disconnect") }
    }
    HorizontalDivider()
    OutlinedButton(onClick = { vm.inspectUsb() }) { Text("USB diagnostics") }
    if (vm.diagnostics.isNotEmpty()) SelectionContainer { Text(vm.diagnostics, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
}

private fun statusLabel(s: MachineState) = when (s) {
    MachineState.READY -> "Ready"; MachineState.BUSY -> "Busy"; MachineState.PAPER_JAM -> "Paper jam"
    MachineState.OUT_OF_PAPER -> "Out of paper"; MachineState.LOW_TONER -> "Low toner"; MachineState.OUT_OF_TONER -> "Out of toner"
    MachineState.COVER_OPEN -> "Cover open"; MachineState.OFFLINE -> "Offline"; MachineState.ERROR -> "Error"; MachineState.UNKNOWN -> "Status unknown"
}
private fun statusColor(s: MachineState, dark: Boolean) = when (s) {
    MachineState.READY -> if (dark) Color(0xFF81C784) else Color(0xFF2E7D32)
    MachineState.BUSY, MachineState.UNKNOWN -> if (dark) Color(0xFF64B5F6) else Color(0xFF1565C0)
    MachineState.LOW_TONER -> if (dark) Color(0xFFFFB74D) else Color(0xFFEF6C00)
    else -> if (dark) Color(0xFFEF9A9A) else Color(0xFFC62828)
}

// ============================================================================== Pages tab

@Composable private fun PagesTab(vm: MainViewModel, onPickPhotos: () -> Unit, onPickFiles: () -> Unit) {
    val listState = rememberLazyListState()
    var dragIndex by remember { mutableIntStateOf(-1) }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onPickPhotos) { Text("Photos") }
            Button(onClick = onPickFiles) { Text("PDF / files") }
            Spacer(Modifier.weight(1f))
            if (vm.entries.isNotEmpty()) TextButton(onClick = { vm.clearPages() }) { Text("Clear all") }
        }
        if (vm.entries.isEmpty()) {
            Spacer(Modifier.height(24.dp))
            Text("Select as many photos or PDFs as you like. You can also open Gallery or WhatsApp, select photos, tap Share and choose “USB Copier Print”.", fontSize = 14.sp)
        } else {
            Text("Touch and hold a page, then drag it to change the order. Tap a page to crop, rotate or resize it.", fontSize = 12.sp)
            LazyColumn(
                state = listState, verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { pos -> dragIndex = listState.layoutInfo.visibleItemsInfo.firstOrNull { pos.y.toInt() in it.offset until it.offset + it.size }?.index ?: -1 },
                        onDrag = { change, _ ->
                            change.consume()
                            val y = change.position.y.toInt()
                            val target = listState.layoutInfo.visibleItemsInfo.firstOrNull { y in it.offset until it.offset + it.size }?.index
                            if (dragIndex >= 0 && target != null && target != dragIndex) { vm.move(dragIndex, target, refresh = false); dragIndex = target }
                        },
                        onDragEnd = { dragIndex = -1; vm.refreshPreview() }, onDragCancel = { dragIndex = -1 }
                    )
                }
            ) {
                itemsIndexed(vm.entries, key = { _, e -> e.id }) { index, e ->
                    PageRow(vm, e, index, dragIndex == index)
                }
            }
        }
    }
}

@Composable private fun PageRow(vm: MainViewModel, e: PageEntry, index: Int, dragging: Boolean) {
    val thumb by produceState<Bitmap?>(null, e.id, e.crop, e.rotation) { value = vm.thumb(e) }
    Card(
        onClick = { vm.editing = e },
        colors = CardDefaults.cardColors(containerColor = if (dragging) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = if (dragging) 8.dp else 1.dp)
    ) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("${index + 1}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(26.dp))
            Box(Modifier.size(width = 56.dp, height = 72.dp).background(Color.White), contentAlignment = Alignment.Center) {
                thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            }
            Column(Modifier.weight(1f)) {
                Text(e.label, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                val tags = listOfNotNull(if (e.crop != null) "cropped" else null, if (e.rotation != 0) "rotated ${e.rotation}°" else null, if (e.scalePercent != 100) "size ${e.scalePercent}%" else null)
                if (tags.isNotEmpty()) Text(tags.joinToString(" · "), fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
            }
            Column {
                TextButton(onClick = { vm.duplicate(e.id) }, contentPadding = PaddingValues(4.dp)) { Text("Copy", fontSize = 12.sp) }
                TextButton(onClick = { vm.remove(e.id) }, contentPadding = PaddingValues(4.dp)) { Text("Remove", fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

// ======================================================================== Edit dialog

@Composable private fun EditDialog(vm: MainViewModel, entry: PageEntry) {
    var rotation by remember { mutableIntStateOf(entry.rotation) }
    var crop by remember { mutableStateOf(entry.crop ?: CropRect.FULL) }
    var scale by remember { mutableIntStateOf(entry.scalePercent) }
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(rotation) { bmp = vm.editorBitmap(entry, rotation) }

    Dialog(onDismissRequest = { vm.editing = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(entry.label, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF202020)), contentAlignment = Alignment.Center) {
                    val b = bmp
                    if (b == null) CircularProgressIndicator() else CropEditor(b.asImageBitmap(), crop, { crop = it }, Modifier.fillMaxSize())
                }
                Text("Crop: drag the corners or edges, or move the frame", fontSize = 12.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val aspect = bmp?.let { it.width.toDouble() / it.height } ?: 1.0
                    AssistChip(onClick = { crop = CropRect.FULL }, label = { Text("Free / none") })
                    listOf("1:1" to 1.0, "4:3" to 4.0 / 3, "3:4" to 3.0 / 4, "3:2" to 1.5, "A4" to 210.0 / 297, "A4 ↔" to 297.0 / 210).forEach { (l, r) ->
                        AssistChip(onClick = { crop = CropEdit.withAspect(aspect, r) }, label = { Text(l) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { rotation = (rotation + 270) % 360; crop = CropRect.FULL }) { Text("⟲ Rotate left") }
                    OutlinedButton(onClick = { rotation = (rotation + 90) % 360; crop = CropRect.FULL }) { Text("Rotate right ⟳") }
                }
                Text("Size on the paper: $scale%  (100% = as the layout places it)", fontSize = 12.sp)
                Slider(value = scale.toFloat(), onValueChange = { scale = ((it / 5).roundToInt() * 5).coerceIn(10, 200) }, valueRange = 10f..200f)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { rotation = 0; crop = CropRect.FULL; scale = 100 }) { Text("Reset") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { vm.editing = null }) { Text("Cancel") }
                    Button(onClick = {
                        val full = crop.w > 0.999 && crop.h > 0.999
                        vm.update(entry.copy(rotation = rotation, crop = if (full) null else crop, scalePercent = scale))
                        vm.editing = null
                    }) { Text("Done") }
                }
            }
        }
    }
}

// ============================================================================ Print tab

@Composable private fun PrintTab(vm: MainViewModel) {
    val js = vm.settings
    val o = js.print
    val caps = vm.capsOrDefault
    Column(Modifier.fillMaxSize()) {
        PreviewCard(vm, Modifier.fillMaxWidth().height(330.dp).padding(8.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle("Copies & pages")
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { vm.updateOptions { it.copy(copies = (it.copies - 1).coerceAtLeast(1)) } }) { Text("−") }
                Text("${o.copies} ${if (o.copies == 1) "copy" else "copies"}", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = { vm.updateOptions { it.copy(copies = (it.copies + 1).coerceAtMost(caps.maxCopies)) } }) { Text("+") }
                Spacer(Modifier.weight(1f)); Text("Collate"); Switch(checked = o.collate, onCheckedChange = { c -> vm.updateOptions { it.copy(collate = c) } })
            }
            OutlinedTextField(js.rangeText, { t -> vm.updateSettings { it.copy(rangeText = t) } }, label = { Text("Pages to print (empty = all), e.g. 1-3, 5") }, singleLine = true, modifier = Modifier.fillMaxWidth())

            SectionTitle("Size on paper")
            val preset = when {
                o.scaling == ScalingChoice.FIT -> "fit"; o.scaling == ScalingChoice.ACTUAL -> "100"
                o.scaling == ScalingChoice.CUSTOM && o.customScalePercent == 75 -> "75"; o.scaling == ScalingChoice.CUSTOM && o.customScalePercent == 50 -> "50"
                else -> "custom"
            }
            Choice("Scaling", listOf("fit" to "Fit to page", "100" to "100%", "75" to "75%", "50" to "50%", "custom" to "Custom"), preset) { p ->
                vm.updateOptions {
                    when (p) {
                        "fit" -> it.copy(scaling = ScalingChoice.FIT); "100" -> it.copy(scaling = ScalingChoice.ACTUAL)
                        "75" -> it.copy(scaling = ScalingChoice.CUSTOM, customScalePercent = 75); "50" -> it.copy(scaling = ScalingChoice.CUSTOM, customScalePercent = 50)
                        else -> it.copy(scaling = ScalingChoice.CUSTOM, customScalePercent = if (it.customScalePercent in listOf(50, 75)) 90 else it.customScalePercent)
                    }
                }
            }
            if (preset == "custom") OutlinedTextField(o.customScalePercent.toString(), { t -> t.toIntOrNull()?.let { v -> vm.updateOptions { it.copy(customScalePercent = v.coerceIn(10, 400)) } } },
                label = { Text("Scale %") }, singleLine = true)
            Choice("Pages per sheet", listOf(1, 2, 4, 6).map { it to if (it == 1) "1" else "$it-up" }, o.numberUp) { n -> vm.updateOptions { it.copy(numberUp = n) } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = js.numbering != null, onCheckedChange = { on -> vm.updateSettings { it.copy(numbering = if (on) NumberStyle.PLAIN else null) } })
                Text("Number the pages")
            }
            if (js.numbering != null) Choice("Number style", listOf(NumberStyle.PLAIN to "1, 2, 3", NumberStyle.OF_TOTAL to "Page 1 of 9"), js.numbering) { st -> vm.updateSettings { it.copy(numbering = st) } }

            SectionTitle("Print density (toner / ink saver)")
            Text("${js.densityPercent}%  —  lower prints lighter and uses less toner. This changes how dark the page is, not the machine's ink level.", fontSize = 12.sp)
            Slider(value = js.densityPercent.toFloat(), onValueChange = { v -> vm.updateSettings { it.copy(densityPercent = ((v / 5).roundToInt() * 5).coerceIn(40, 140)) } }, valueRange = 40f..140f)

            SectionTitle("Paper")
            Choice("Size", caps.offeredSizes().map { it as MediaSize? to it.label } + (null to "Default"), o.paper) { p -> vm.updateOptions { it.copy(paper = p) } }
            val trays = listOf(TrayChoice.AUTO to "Auto", TrayChoice.TRAY_1 to "Tray 1", TrayChoice.TRAY_2 to "Tray 2", TrayChoice.TRAY_3 to "Tray 3", TrayChoice.TRAY_4 to "Tray 4", TrayChoice.BYPASS to "Bypass")
                .filter { it.first == TrayChoice.AUTO || PrintMapper.resolveSource(caps, it.first) != null }
            Choice("Tray", trays, o.tray) { t -> vm.updateOptions { it.copy(tray = t) } }
            val types = listOf(null to "Printer default", MediaTypeChoice.PLAIN to "Plain", MediaTypeChoice.HEAVY to "Heavy", MediaTypeChoice.CARDSTOCK to "Cardstock", MediaTypeChoice.GLOSSY to "Glossy", MediaTypeChoice.ENVELOPE to "Envelope", MediaTypeChoice.LABELS to "Labels")
                .filter { it.first == null || PrintMapper.resolveType(caps, it.first!!) != null }
            Choice("Type", types, o.mediaType) { t -> vm.updateOptions { it.copy(mediaType = t) } }
            if (o.tray == TrayChoice.BYPASS && o.mediaType == null) Text("Tip: set the media type when using the bypass tray so the fuser temperature matches the paper.", fontSize = 12.sp, color = MaterialTheme.colorScheme.tertiary)

            SectionTitle("Output")
            Choice("Colour", listOf(ColorChoice.FULL_COLOR to "Full colour", ColorChoice.GRAYSCALE to "Grayscale", ColorChoice.BLACK_WHITE to "Black & white"), o.color) { c -> vm.updateOptions { it.copy(color = c) } }
            if (caps.canDuplex) Choice("Sides", listOf(Sides.ONE_SIDED to "1-sided", Sides.LONG_EDGE to "2-sided long edge", Sides.SHORT_EDGE to "2-sided short edge"), o.sides) { sd -> vm.updateOptions { it.copy(sides = sd) } }
            Choice("Quality", listOf(Quality.DRAFT to "Draft", Quality.STANDARD to "Standard", Quality.HIGH to "High"), o.quality) { q -> vm.updateOptions { it.copy(quality = q) } }
            if (caps.canStaple || caps.canPunch) Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (caps.canStaple) { Text("Staple"); Switch(o.staple, { v -> vm.updateOptions { it.copy(staple = v) } }) }
                if (caps.canPunch) { Text("Punch"); Switch(o.punch, { v -> vm.updateOptions { it.copy(punch = v) } }) }
            }
            Spacer(Modifier.height(4.dp))
        }
        Button(onClick = { vm.print() }, enabled = vm.entries.isNotEmpty() && vm.session != null && vm.status?.canPrint != false, modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Text(if (vm.session == null) "Connect a printer to print" else "Print ${vm.preview?.pages ?: vm.entries.size} page(s)")
        }
    }
}

/** The sheet exactly as it will come out of the printer: layout, scaling, numbering, density and grayscale applied. */
@Composable private fun PreviewCard(vm: MainViewModel, modifier: Modifier) {
    val p = vm.preview
    val o = vm.settings.print
    Card(modifier) {
        Column(Modifier.padding(8.dp)) {
            Box(Modifier.fillMaxWidth().weight(1f).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                val b = p?.bitmap
                when {
                    b != null -> Image(b.asImageBitmap(), "Print preview", Modifier.fillMaxSize().padding(4.dp), contentScale = ContentScale.Fit)
                    p?.error != null -> Text(p.error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(12.dp))
                    else -> Text("Add pages to see exactly how they will print", fontSize = 13.sp)
                }
            }
            if (p?.bitmap != null) {
                val parts = listOfNotNull(
                    (o.paper?.label ?: "A4") + if (p.landscape) " landscape" else "",
                    "pages at ${p.scaleText}",
                    if (o.numberUp > 1) "${o.numberUp}-up" else null,
                    if (o.color != ColorChoice.FULL_COLOR) "grayscale" else null,
                    if (vm.settings.densityPercent != 100) "density ${vm.settings.densityPercent}%" else null,
                    if (vm.settings.numbering != null) "numbered" else null,
                    if (o.copies > 1) "× ${o.copies}" else null
                )
                Text(parts.joinToString(" · "), fontSize = 12.sp, style = MaterialTheme.typography.labelMedium)
                if (p.overflow) Text("Part of a page extends beyond the paper and will be cut off.", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = { vm.showSheet(p.sheet - 1) }, enabled = p.sheet > 0) { Text("◀") }
                    Text("Sheet ${p.sheet + 1} of ${p.sheets}", fontSize = 12.sp)
                    TextButton(onClick = { vm.showSheet(p.sheet + 1) }, enabled = p.sheet < p.sheets - 1) { Text("▶") }
                }
            }
        }
    }
}

// =============================================================================== Jobs tab

@Composable private fun JobsTab(vm: MainViewModel, onSave: (ByteArray) -> Unit) {
    var section by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = section == 0, onClick = { section = 0 }, label = { Text("Print queue") })
            FilterChip(selected = section == 1, onClick = { section = 1 }, label = { Text("Scan") })
        }
        if (vm.session == null) { Text("Connect a printer first."); return@Column }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (section == 0) QueueSection(vm) else ScanSection(vm, onSave)
        }
    }
}

@Composable private fun QueueSection(vm: MainViewModel) {
    SectionTitle("Jobs on the printer")
    if (vm.jobs.isEmpty()) Text("No active jobs.")
    vm.jobs.forEach { j ->
        Card { Column(Modifier.padding(12.dp)) {
            Text("#${j.id}  ${j.name}", style = MaterialTheme.typography.titleSmall)
            Text(j.state.name.lowercase().replace('_', ' ') + (j.sheetsCompleted?.let { " · $it sheets done" } ?: ""), fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.jobAction(j.id, "cancel") }) { Text("Cancel") }
                if (j.state == JobState.HELD) OutlinedButton(onClick = { vm.jobAction(j.id, "release") }) { Text("Resume") }
                else if (j.state == JobState.PENDING) OutlinedButton(onClick = { vm.jobAction(j.id, "hold") }) { Text("Hold") }
            }
        } }
    }
    Text("IPP has no real pause for a job that is already printing; Hold only works while it is still waiting.", fontSize = 11.sp)
}

@Composable private fun ScanSection(vm: MainViewModel, onSave: (ByteArray) -> Unit) {
    val s = vm.scanSettings
    Text("Scanning over USB works only if the machine offers eSCL (AirScan) on its USB connection.", fontSize = 12.sp)
    Choice("Source", listOf(ScanSource.PLATEN to "Glass", ScanSource.FEEDER to "Document feeder"), s.source) { vm.scanSettings = s.copy(source = it) }
    Choice("Colour", listOf(ScanColor.COLOR to "Colour", ScanColor.GRAY to "Gray", ScanColor.MONO to "B&W"), s.color) { vm.scanSettings = s.copy(color = it) }
    Choice("Resolution", listOf(150, 300, 600).map { it to "$it dpi" }, s.dpi) { vm.scanSettings = s.copy(dpi = it) }
    Button(onClick = { vm.scan() }) { Text("Scan") }
    vm.scans.forEachIndexed { i, bytes ->
        val bmp = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 4 }) }
        Card { Column(Modifier.padding(8.dp)) {
            bmp?.let { Image(it.asImageBitmap(), "Scan ${i + 1}", Modifier.fillMaxWidth()) }
            OutlinedButton(onClick = { onSave(bytes) }) { Text("Save page ${i + 1}") }
        } }
    }
}
