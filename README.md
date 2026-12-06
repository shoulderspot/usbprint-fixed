# USB Copier Print (Android) – wired printing to a Xerox copier

See `docs/ARCHITECTURE.md` for the design, wireframes, mapping tables and the real-printer test checklist.

## Build the APK without installing Android Studio
1. Create a free GitHub repository and upload this whole folder (keep `.github/workflows/build-apk.yml`).
2. Open **Actions → Build APK → Run workflow**. It runs the protocol self-test, then builds the APK.
3. Download the `app-debug-apk` artifact, copy `app-debug.apk` to the phone, allow "install unknown apps", install.

## Build locally (needs JDK 17 + Android SDK)
```
./gradlew :core:selfTest        # protocol + editing self-tests (103 checks), no phone needed
./gradlew :app:assembleDebug    # APK in app/build/outputs/apk/debug/
```

## Layout
```
core/  pure Kotlin protocol stack (IPP, HTTP-over-USB, eSCL, PWG raster, PJL) + self-test with a fake Xerox-style printer
app/   Android app: USB host, session, document preparation, Compose UI
docs/  ARCHITECTURE.md, sample-test-page.pdf
```
Status: the core is tested (103 checks), the non-UI Android layer and the ViewModel compile; the Compose screens have not been compiled
here and nothing has been tried on a real copier yet. See docs/ARCHITECTURE.md §9 for what changed in this version.
