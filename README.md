# SheetSage2 Android

An on-device Android app that transcribes a song into a lead sheet — ABC notation, MIDI and chords — with no cloud and no server.

**Originally created by MD. Shamim Masud Rabby** — licensed under the [MIT License](LICENSE). See [NOTICE](NOTICE) for attribution.

## Overview

SheetSage2 Android runs the SheetSage2/YuE2 transcription engine entirely on the phone. Pick a song, and the app produces a lead sheet (ABC), MIDI output and chord information, then auto-exports the results to `Download/SheetSage2/<song>/` where any other app can pick them up.

The working configuration is **Device CPU, Model Q8_0, Threads Auto**. A song of up to 5 minutes takes roughly **7–9 minutes** in total, because the encoder always processes one full 300-second window.

## Screenshots

| | |
|---|---|
| <img src="docs/screenshots/01-home-and-score.jpg" width="260" alt="Home screen with Q8 model ready, a song loaded, and the engraved lead sheet with VOC and INS staves and chords"> | <img src="docs/screenshots/02-score-and-export.jpg" width="260" alt="Results with detected BPM, key and meter, the ABC notation with Export / Share and Copy ABC, and the Library of recent transcriptions"> |
| **Home & score** — CPU model (Q8) ready, a song loaded, and the finished engraved lead sheet with chords | **Results, export & library** — detected BPM, key and meter over the ABC notation; export or share the result, copy the ABC, and find past transcriptions in the Library |
| <img src="docs/screenshots/03-settings-theme-and-device.jpg" width="260" alt="Full-screen score view: the engraved lead sheet with VOC and INS staves, fit to width with zoom controls"> | <img src="docs/screenshots/04-settings-model-and-threads.jpg" width="260" alt="Settings: Model Auto (Q8 on CPU, F32 on GPU) and CPU Threads set to Auto"> |
| **Full-screen score** — the engraved sheet at full width; pinch, or use the − / + buttons, to zoom in on any passage, and Fit to width returns to the full page | **Settings — model & threads** — Model: Auto (Q8 on CPU, F32 on GPU, recommended); Q8_0 is 1.01 GB, F32 is 2.76 GB; CPU Threads: Auto |
| <img src="docs/screenshots/05-library-and-log.jpg" width="260" alt="Library of recent transcriptions, each with date, BPM and key"> | <img src="docs/screenshots/06-transcription-log.jpg" width="260" alt="Transcription log showing the on-device engine decoding, MIDI generated, and files saved to Download/SheetSage2"> |
| **Library** — recent transcriptions are kept with their detected BPM and key | **Transcription log** — the on-device engine at work: audio encoded and decoded locally, MIDI generated, files saved to `Download/SheetSage2/<song>/` |

## How It Works

1. **Install the app** — install the signed APK from the [Releases](https://github.com/Rabbyorton/SheetSage2-Android/releases) page. It installs as an update over previous versions, keeping your models and library.
2. **Download the model once** — on first use, download the CPU model (Q8, 1.01 GB) from the home screen. After that, everything runs **locally and offline** — no account, no upload, no server.
3. **Open a song** — tap **Open Song…** and pick an MP3/WAV file. You can play the original first to check it is the right file.
4. **Tap TRANSCRIBE** — the engine runs on-device (recommended: **CPU — full strength, Model: Auto / Q8_0, CPU Threads: Auto**). Transcription runs as a protected service, so it is safe to leave the screen while it works. A song of up to 5 minutes takes roughly **7–9 minutes**, because the encoder always processes one full 300-second window.
5. **Read the lead sheet** — the result opens as a rendered score with chords. Switch between **Melody + chords** and **Melody**, listen back with **Listen**, fix notes with **Edit**, save it to the **Songbook**, or shift the voice with **Voice −8va / +8va**.
6. **Export and use it anywhere** — tap **Export ABC + MIDI to Downloads**, or use the **MIDI** and **PDF** buttons. Finished transcriptions are also auto-exported to `Download/SheetSage2/<song>/`, ready to open in a DAW or notation app.
7. **Find it again in the Library** — every transcription is kept under **Library — Recent Transcriptions** with its detected BPM and key.

## Features

- **Fully on-device transcription** — song → lead sheet (ABC), MIDI and chords, computed locally on the phone.
- **CPU + Q8_0 engine** — quantised model running on CPU with automatic thread selection; no account, no upload, no network needed.
- **Accurate ABC → MIDI conversion (since v1.26)** — per-voice tracks, `Z` multi-measure rests honoured, mid-song key and meter changes applied, and corrected chord voicings.
- **Engraved score view** — the lead sheet is rendered by the ABCjs notation engine (the same notation engine as the GenerateMIDI desktop app): real clefs and a real music font, both VOC and INS staves, correct beaming and spacing, plus a full-screen view with fit-to-width and pinch zoom.
- **Faster transcription** — the engine automatically uses the best instruction set your CPU supports, and Smart Auto picks the thread count for your phone.
- **Compact Library** — recent transcriptions in compact rows, with search, sorting and automatic duplicate cleanup.
- **PDF from the same engraving** — the exported PDF is printed from the same engraved score you see on screen.
- **Automatic export** — finished transcriptions are exported to `Download/SheetSage2/<song>/`.
- **Installs as an update** — signed with a consistent keystore, so new versions install over older ones without losing data or models.

## Tech Stack

- **Platform:** Android (developed and tested on Xiaomi Redmi Turbo 3, Snapdragon 8s Gen 3 / Adreno 735, HyperOS)
- **App:** native Java (`MainActivity`, `EngineService`, `AbcMidi`, `DisplayAbc`); score rendering by the ABCjs notation engine
- **Engine:** native SheetSage2/YuE2 engine, Q8_0 quantisation, CPU inference
- **Output formats:** ABC notation, MIDI, PDF, MusicXML

## Project Structure

```
app/                          Android app
  AndroidManifest.xml
  build-apk.sh                APK build script
  src/com/rabby/sheetsage2/
    MainActivity.java         Main UI
    EngineService.java        Transcription engine service
    AbcMidi.java              ABC → MIDI converter
    DisplayAbc.java           Display-score preparation for ABCjs
  assets/                     ABCjs notation engine and score page
  engine/                     Native engine
engine/                       Engine support files
docs/screenshots/             App screenshots used in this README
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

**v1.40 (version code 50, built 7 December 2026)** — current release. The score is now engraved by the ABCjs notation engine, with a full-screen fit-to-width and zoom view and short VOC / INS staff labels; the engine automatically uses the best instruction set your CPU supports, with smarter Auto thread selection; the Library is compact, with search and sort; and the PDF export is printed from the same engraved score. It installs as an update over v1.26, keeping your models and library.

## Notes / Limitations

- **CPU is the working path.** GPU acceleration is not currently functional on Snapdragon 8s Gen 3 / Adreno 735 under HyperOS: Vulkan Q8 shaders do not compile, and OpenCL is blocked in the Qualcomm driver initialisation. GPU failure falls back to CPU automatically.
- Transcription time is dominated by the fixed 300-second encoder window, so short songs take about as long as 5-minute ones.
- In the engraved score view, tapping a note highlights it; playback does not move a highlight across the score.
- Compatibility with 16 KB page-size devices is a remaining risk.

## License

MIT License — see [LICENSE](LICENSE) for the full text.

Copyright (c) 2026 MD. Shamim Masud Rabby

Third-party components included in this repository, such as the yue2.cpp engine under `engine/`, remain under their own respective licenses.
