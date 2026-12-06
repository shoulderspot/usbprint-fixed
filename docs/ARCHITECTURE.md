# USB Copier Print – architecture, wireframes, roadmap

Wired (USB-OTG) printing, scanning and job control from an Android phone to a Xerox copier/MFP. No Wi-Fi, no cloud,
and the app has **no INTERNET permission**, so it cannot go online.

## 0. What is verified and what is not

| Part | Status |
|---|---|
| Protocol core (`core/`): HTTP-over-USB, IPP codec, capability + status parsing, option→IPP mapping, job control, eSCL scanning, PWG raster, PJL, N-up maths, test pages, **crop/rotate maths, sheet layout + scale, numbering, density, drag-reorder, crop-handle logic, JPEG-PDF writer** | **Compiled with Kotlin 2.0 and run: 103 checks pass** (plus 200,000 randomised crop drags) against a simulated Xerox-style printer that answers in 64-byte USB packets with chunked HTTP, rejects values it did not advertise, etc. |
| Generated test PDF | Independently accepted by `qpdf --check`, `pypdf`, and rendered with `pdftoppm` |
| PWG raster output | Independently decoded by a separate Python decoder written from the spec (every byte consumed) |
| Android layer (`UsbPrinterManager`, `UsbBulkPipe`, `PrinterSession`, `DocumentPrep`, …) | **Compiles cleanly against the Android 34 SDK.** Not executed (no phone/emulator here) |
| ViewModel | Compiles against stand-in Compose/lifecycle/coroutines stubs (types verified) |
| Compose screens | **Not compiled** (Compose libraries could not be fetched here). Uses only standard Material 3 APIs; expect to fix small compile errors on first build |
| Anything against a real Xerox machine | **Not tested.** The simulated printer is my own code, so it proves internal consistency, not compatibility |

## 1. Tech stack: native Kotlin, not Flutter

* USB host access (`UsbManager`, bulk transfers, claiming interfaces, alternate settings) is Android-only API. Flutter would still need
  a Kotlin plugin for all of it, so you get two codebases for no gain.
* Jetpack Compose gives the UI; the whole protocol stack is plain Kotlin/JVM (`core/`) with no Android dependency, so it is unit-testable
  on a PC (that is what `gradle :core:selfTest` does).
* Printing does **not** go through Android's `PrintService` framework: that framework hands you a finished PDF without tray, media-type,
  stapling or bypass control, which is the whole point of this app.

## 2. Architecture

```
┌──────────── app (Android) ────────────┐        ┌────────────── core (pure Kotlin/JVM) ───────────────┐
│ Compose UI  ←→  MainViewModel         │        │ PrintOptions ──PrintMapper──► IPP attributes         │
│   Printer | Print | Queue | Scan      │        │ PrinterCaps / PrinterStatus  ◄── IPP responses       │
│                                       │        │ IppClient  (Print-Job, Get-Jobs, Cancel, Hold, …)    │
│ DocumentPrep  PDF/JPG/PNG → PDF/PWG   │ ─────► │ EsclClient (scan over the same channel)              │
│ PreviewLoader (PdfRenderer)           │        │ HttpOverPipe  (HTTP/1.1 over a USB pipe)             │
│ PrinterSession (channels, locking)    │        │ PwgRaster · Pjl · TestDocuments · Nup · PageRanges   │
│ UsbPrinterManager → UsbBulkPipe ──────┼──USB──►│ UsbPipe  (interface implemented by the Android layer)│
└───────────────────────────────────────┘        └───────────────────────────────────────────────────────┘
```

**Why IPP-over-USB first.** USB interface class 7 / subclass 1 / protocol 4 carries ordinary HTTP, so the printer answers the same
IPP and eSCL requests it would answer on a network. One protocol then gives: capabilities (trays, sizes, media types, duplex, finishing),
live status (state, jam, paper, toner, levels), job control, and scanning. Nothing needs to be hard-coded per model.

| USB protocol | Support | Status | Trays/media | Scan |
|---|---|---|---|---|
| 4 – IPP-USB | full | IPP `printer-state-reasons`, marker levels | read from the printer | eSCL if offered |
| 2 – raw, two-way (PCL/PS/PDF) | print via PJL job header | PJL `INFO STATUS` (best effort) | PJL `MEDIASOURCE`, `MEDIATYPE`, `PAPER` | no |
| 1 – raw, one-way | print only | none | PJL if the printer honours it | no |

**Document formats**, chosen from `document-format-supported`: PDF goes straight through when the printer takes PDF and can do the
requested layout itself. Otherwise the phone renders pages (`DocumentPrep`): custom scale %, N-up when the printer has none, page ranges
when unsupported, and printers that accept only **PWG raster** (mandatory on every IPP-Everywhere printer). PostScript/PCL generation for
old raw-only machines is a roadmap item.

**Parallel channels.** IPP-USB devices expose at least two protocol-4 interfaces. The app claims all of them: one carries the upload, the
other keeps answering status/queue polls during a long print.

## 3. Feature → protocol mapping (`PrintMapper`)

| Feature | IPP attribute | PJL fallback |
|---|---|---|
| Tray: auto / 1-4 / bypass | `media-col/media-source` using the keyword the printer reports (`tray-N`, `by-pass-tray`, `manual`, …) | `MEDIASOURCE=AUTO/TRAYn/MANUALFEED` |
| Paper A6 A5 A4 A3 Legal Letter, custom | `media-col/media-size` (x/y in 1/100 mm), or `media` keyword | `PAPER=…` |
| Media type (plain, heavy, card, glossy, envelope, labels) | `media-col/media-type` (`stationery`, `stationery-heavyweight`, `cardstock`, `photographic-glossy`, `envelope`, `labels`); drives fuser temperature | `MEDIATYPE=…` |
| Colour / grayscale / B&W | `print-color-mode` = `color` / `monochrome` / `bi-level` (if offered) | `RENDERMODE` |
| Duplex | `sides` = `one-sided` / `two-sided-long-edge` / `two-sided-short-edge` | `DUPLEX`, `BINDING` |
| Copies, collate | `copies`, `multiple-document-handling` / `sheet-collate` | `QTY` |
| Staple / punch | `finishings` 4 / 5 (only if listed in `finishings-supported`) | `STAPLEOPTION`, `PUNCH` |
| Fit / actual | `print-scaling` = `fit` / `none` | – |
| Custom scale %, N-up when unsupported | done on the phone (`DocumentPrep`, `Nup`) | done on the phone |
| N-up 2/4/6 | `number-up` when listed, else phone layout | – |
| Page range | `page-ranges` when supported, else pages are cut on the phone | – |
| Quality draft/standard/high | `print-quality` 3/4/5 | `RESOLUTION`, `ECONOMODE` |

Rule: **never send what the printer did not advertise.** Unsupported choices are dropped and returned as a warning
(for example "Hole punching is not available on this printer"); the UI hides options the printer does not report.

## 4. Hardware reality check (read this before buying a cable)

* The phone must support **USB host (OTG)** and the copier must have a **USB device port, the square "Type-B" socket** used by desktop
  printers. Many copiers only have a flat **Type-A** socket for memory sticks; that socket cannot receive jobs from a phone.
  Check the model's spec sheet for "USB Type B / device port".
* Whether a given Xerox model offers IPP-USB, PDF direct, PWG raster, or only PCL/PostScript over USB depends on the model and
  firmware. **Run "USB diagnostics" first** (Printer tab) and send me the output.
* Xerox's USB vendor id is commonly `0x0924`; the app does not depend on it and matches any printer-class interface.
* **Scanning over USB works only if the machine serves eSCL on its USB interface.** Proprietary Xerox scan drivers (TWAIN/WIA) are not
  reachable from Android. If the machine lacks eSCL the Scan tab shows a clear error instead of failing silently.
* IPP has no "pause" for a job already printing; the app offers Cancel always, and Hold/Resume for jobs still waiting.
* Document conversion: PDF/JPG/PNG are native. **DOCX cannot be rendered on Android without a conversion engine** (roadmap §7).

## 5. What I took from NokoPrint (public information only)

NokoPrint is closed source, so this is based on its public store description, not its code. Features it advertises that shaped this design:

| NokoPrint feature (public listing) | Adopted here |
|---|---|
| USB-OTG printing alongside Wi-Fi, with Xerox among supported brands | USB-first design, Xerox-aware but not Xerox-only |
| Options shown depend on the printer: paper size, paper type, tray, copies, collate, page range, quality | Capabilities are *read from the printer*; the UI only offers what it reports |
| Several pages per sheet | N-up, done by the printer when possible, by the phone otherwise |
| Print preview before sending | Preview tab for PDFs/images with page navigation |
| Photo printing, scaling, borderless | Fit / actual / custom scale; borderless is a roadmap item |
| Office documents, web pages | DOCX is a roadmap item (needs a converter); web pages are out of scope |
| Works with many printers without per-model drivers | Standards first (IPP, PWG raster); raw PCL/PS only as a fallback |

## 6. Wireframes

```
 ┌ Printer ────────────────────┐   ┌ Print ──────────────────────┐
 │ USB Copier Print            │   │ [ Choose PDF or photo ]     │
 │ Detected USB printers       │   │ ┌─────────────────────────┐ │
 │ ┌─────────────────────────┐ │   │ │      page preview       │ │
 │ │ Xerox VersaLink C405    │ │   │ └─────────────────────────┘ │
 │ │ IPP over USB · 0924:xxxx│ │   │        ◀  Page 2 of 9  ▶    │
 │ │ [Connect]               │ │   │ COPIES & PAGES              │
 │ └─────────────────────────┘ │   │ [−] 2 copies [+]  Collate ◉ │
 │  ── after connecting ──     │   │ Pages (All)(Current)(Custom)│
 │ ● Ready      (green)        │   │ PAPER                       │
 │ Black toner ▓▓▓▓▓▓▓░░░ 70%  │   │ Size (A4)(A3)(A5)(Legal)…   │
 │ Supports: pdf, pwg-raster   │   │ Tray (Auto)(Tray 1)(Bypass) │
 │ [Print a test page]         │   │ Type (Plain)(Heavy)(Glossy) │
 │ [Disconnect] [USB diag.]    │   │ OUTPUT                      │
 ├─────────────────────────────┤   │ Colour (Full)(Gray)(B&W)    │
 │ Printer│Print│Queue│Scan    │   │ Sides (1)(2 long)(2 short)  │
 └─────────────────────────────┘   │ Staple ◉  Punch ○           │
                                   │ LAYOUT  (Fit)(100%)(Custom) │
 ┌ Queue ──────────────────────┐   │ Pages/sheet (1)(2-up)(4-up) │
 │ #12 Invoice.pdf             │   │ [          Print          ] │
 │ processing · 3 sheets done  │   └─────────────────────────────┘
 │ [Cancel]                    │   ┌ Scan ───────────────────────┐
 │ #13 Report.pdf   pending    │   │ Source (Glass)(Feeder)      │
 │ [Cancel] [Hold]             │   │ Colour (Colour)(Gray)(B&W)  │
 └─────────────────────────────┘   │ Resolution (150)(300)(600)  │
                                   │ [Scan]   thumbnails [Save]  │
 Status colours: Ready green,      └─────────────────────────────┘
 Busy blue, Low toner orange,
 Jam / Out of paper / Cover open / Out of toner red.
```

## 7. Roadmap

| Phase | Goal | Status |
|---|---|---|
| 0 | Build the APK (GitHub Actions, free) and install it | ready, see README |
| 1 | Detect → permission → connect → status → test page | code done, **needs a real machine** |
| 2 | PDF/JPG/PNG printing with all options | code done, validate each option (checklist below) |
| 3 | Queue: list, cancel, hold/resume | code done (IPP) |
| 4 | Scanning (eSCL) | code done, only works if the machine offers eSCL |
| 5 | Raw-USB-only machines: render pages to PCL 6 / PostScript | not started |
| 6 | DOCX: convert on-device (a library such as docx4j/POI is large) or require PDF export | not started |
| 7 | Polish: settings presets, remembered printer, error text from real devices, borderless photos, Play Store build | not started |

### First test on the real copier (≈15 minutes)

1. Install the APK. Plug OTG adapter → USB-A→B cable → copier. Android should offer to open the app; accept the USB permission.
2. **Printer tab → USB diagnostics.** Screenshot or copy the text. It shows whether the machine exposes IPP-USB (`class=7 sub=1 proto=4`).
3. Connect. Expected: model name, "Ready", toner bars, a list of formats/trays. If it connects as "Raw USB", expect limited status.
4. **Print a test page.** Success = A4 page with a blue header and four colour squares.
5. Then check each option with a real file and write down pass/fail:

| Test | Expected |
|---|---|
| Tray 2 / Bypass + Cardstock | paper comes from that tray, fuser runs for heavy stock |
| A5 / A3 / Legal | correct size selected |
| Duplex long vs short edge | flip direction correct (check a landscape page too) |
| Grayscale / B&W on a colour page | no colour toner used |
| 3 copies, collate on/off | order 1,2,3 1,2,3 vs 1,1,1 2,2,2 |
| Staple | stapled (only offered if the machine reports it) |
| 4-up, custom 80 % | four pages per sheet, scaled |
| Page range 2-3, 5 | only those pages |
| Open the paper tray during a print | status changes to out of paper / cover open within ~4 s |
| Cancel from Queue | job disappears from the machine |

## 8. Risks

* The machine does not expose IPP-USB or a USB device port → only raw printing, or no phone printing at all (diagnostics tells you which).
* A model with quirks in `printer-state-reasons` or tray keywords → adjust `PrinterStatus.from` / `resolveSource` with the real values.
* Large rasterised jobs on a low-memory phone: capped at 300 dpi and one sheet in memory at a time.
* Android 14 background restrictions and OEM USB quirks: test on the actual phone model.

## 9. Version 2: multi-page jobs, editing and live preview

| Request | What was built | How it was checked |
|---|---|---|
| Select more than one image | **Photos** (system gallery picker, up to 50), **PDF / files** (multi-select), and **Share → USB Copier Print** from Gallery, WhatsApp, Files (`SEND` and `SEND_MULTIPLE` intent filters). Files are copied into private storage immediately, so a share link expiring does not matter. Every PDF page becomes its own entry. | Compiles; intent logic not runnable here |
| Disconnects when the app is closed | The USB session now belongs to `PrinterHub` in the `Application`, not to the screen, so leaving the app or rotating the phone keeps the printer connected. The last printer is remembered and **reconnected automatically** on start and when the cable is plugged in. If Android kills the whole app process, the next start reconnects (one USB permission tap at most). | Compiles; not runnable here |
| Settings applied to the paper are not shown | **Live preview** on the Print tab: the real sheet is rendered with the same code that prints it – paper size, Fit/100 %/75 %/50 %/custom scaling, N-up, numbering, density, grayscale, per-page size – and reports the applied size ("pages at 74 %"), warns when a page would be cut off, and lets you flip through sheets. It updates as you change any option. | Layout maths tested (A4→A4 fit ≈ 96 %, A3→A4 ≈ 68 %, 2-up, numbering strip); rendering code compiles |
| Crop tool | Tap a page → crop frame with draggable corners/edges, rule-of-thirds, presets (1:1, 4:3, 3:4, 3:2, A4). | Crop↔rotation mapping pixel-exact for 30 cases; hit-testing and dragging tested, incl. 200,000 random drags (found and fixed a rounding crash) |
| Rotate / resize | Rotate left/right and a **per-page size slider (10–200 %)** in the same editor. | Layout multiplier tested |
| Page numbers | Checkbox + style (`3` or `Page 3 of 9`), numbering runs across the whole job; space is reserved under each page so numbers never overlap content. | Numbering + reserved-space layout tested; drawn by the same renderer as the preview |
| Drag to reorder | Touch-and-hold a page, drag; copy / remove buttons per page. | `ListMove` tested; gesture code not runnable here |
| Dark mode | Auto / Light / Dark button in the top bar (remembered), status colours adapt. | Not runnable here |
| "Ink level adjuster" | A **print density** slider (40–140 %). Lower prints lighter and uses less toner. | Density maths tested. **Note:** no app can change the machine's actual ink/toner level; this adjusts how dark the page is. Draft quality in the printer is the other toner saver |
| Preview before printing | Same as the live preview; nothing is sent until you press Print. | – |

**How jobs are built now:** an *untouched* single PDF still goes to the printer as the original vector file. Anything edited, merged,
numbered, density-adjusted or custom-scaled is rendered on the phone at 150–300 dpi and sent as a JPEG-in-PDF (about 20× smaller than
Android's own PdfDocument output) or as PWG raster for printers without PDF. Page numbers are therefore part of the rendered page, not
a PDF text layer.

**Known limits:** very small crops of a PDF page are limited to 4096 px on the long side before cutting; photos are assumed to be
300 dpi when computing "actual size"; the drag list does not auto-scroll while dragging near the screen edge (long lists: drag in steps or
use Remove/Copy); black-and-white threshold applies to the raster path only.
