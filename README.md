# SheetSage2 Android

An on-device Android app that transcribes a song into a lead sheet — ABC notation, MIDI and chords — with no cloud and no server.

**Originally created by MD. Shamim Masud Rabby** — licensed under the [MIT License](LICENSE). See [NOTICE](NOTICE) for attribution.

## Overview

SheetSage2 Android runs the SheetSage2/YuE2 transcription engine entirely on the phone. Pick a song, and the app produces a lead sheet (ABC), MIDI output and chord information, then auto-exports the results to `Download/SheetSage2/<song>/` where any other app can pick them up.

The working configuration is **Device CPU, Model Q8_0, Threads Auto**. A song of up to 5 minutes takes roughly **7–9 minutes** in total, because the encoder always processes one full 300-second window.

## Features

- **Fully on-device transcription** — song → lead sheet (ABC), MIDI and chords, computed locally on the phone.
- **CPU + Q8_0 engine** — quantised model running on CPU with automatic thread selection; no account, no upload, no network needed.
- **Accurate ABC → MIDI conversion (v1.26)** — per-voice tracks, `Z` multi-measure rests honoured, mid-song key and meter changes applied, and corrected chord voicings.
- **Score view** — renders the lead sheet in-app (first voice; the initial key signature is drawn).
- **Automatic export** — finished transcriptions are exported to `Download/SheetSage2/<song>/`.
- **Installs as an update** — signed with a consistent keystore, so new versions install over older ones without losing data or models.

## Tech Stack

- **Platform:** Android (developed and tested on Xiaomi Redmi Turbo 3, Snapdragon 8s Gen 3 / Adreno 735, HyperOS)
- **App:** native Java (`MainActivity`, `EngineService`, `AbcMidi`, `ScoreView`)
- **Engine:** native SheetSage2/YuE2 engine, Q8_0 quantisation, CPU inference
- **Output formats:** ABC notation, MIDI

## Project Structure

```
app/                          Android app
  AndroidManifest.xml
  build-apk.sh                APK build script
  src/com/rabby/sheetsage2/
    MainActivity.java         Main UI
    EngineService.java        Transcription engine service
    AbcMidi.java              ABC → MIDI converter
    ScoreView.java            Lead-sheet score rendering
  engine/                     Native engine
engine/                       Engine support files
```

> The signing keystore is **never** stored in this repository.

## Getting Started

1. Build the APK with `app/build-apk.sh` (requires the Android build toolchain and a locally supplied signing keystore), or install a pre-built signed APK.
2. Install on the device — it installs as an update over previous versions.
3. On first use, let the app set up its model files, then choose **Device: CPU**, **Model: Q8_0**, **Threads: Auto** in settings.

> If the app freezes on launch, force-stop it — do **not** clear app data, as that deletes the downloaded models.

## Usage

1. Open the app and pick a song from the library or storage.
2. Start transcription and wait — roughly 7–9 minutes for a song up to 5 minutes long.
3. View the lead sheet in the score view; finished results are exported automatically to `Download/SheetSage2/<song>/` as ABC and MIDI.

## Current Status

**v1.26 (version code 36, built 3 December 2026)** — current release, built on the v1.25 lead-sheet baseline. v1.26 fixes the ABC → MIDI converter (per-voice tracks, honoured `Z` rests, applied key/meter changes, corrected chord voicings); host tests passed against the reference parser, and the build was confirmed working on-device. This is the canonical Android baseline going forward.

## Notes / Limitations

- **CPU is the working path.** GPU acceleration is not currently functional on Snapdragon 8s Gen 3 / Adreno 735 under HyperOS: Vulkan Q8 shaders do not compile, and OpenCL is blocked in the Qualcomm driver initialisation. GPU failure falls back to CPU automatically.
- Transcription time is dominated by the fixed 300-second encoder window, so short songs take about as long as 5-minute ones.
- The score view draws the first voice and the initial key signature only.
- Compatibility with 16 KB page-size devices is a remaining risk.

## License

MIT License — see [LICENSE](LICENSE) for the full text.

Copyright (c) 2026 MD. Shamim Masud Rabby

Third-party components included in this repository, such as the yue2.cpp engine under `engine/`, remain under their own respective licenses.
