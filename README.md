# PDF Reader Aloud

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](https://www.gnu.org/licenses/gpl-3.0)
[![Platform: Android 8.0+](https://img.shields.io/badge/Platform-Android%208.0%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![TTS: sherpa-onnx](https://img.shields.io/badge/TTS-sherpa--onnx-orange)](https://github.com/k2-fsa/sherpa-onnx)

**Android app that reads local PDFs aloud with on-device neural voices: no cloud, no account, and no network after a one-time voice download.**

Open a PDF and the app extracts its text, cleans it up for listening, and speaks it sentence by
sentence with a Piper or Kokoro neural voice running on the phone's CPU through sherpa-onnx.
English only. Built for personal use with free and open-source parts only.

## Features

- Opens local PDFs from the file picker or from **Open with… / Share** in other apps
- Repairs PDF text for listening: un-wraps lines, joins hyphenated words, drops page numbers and running headers/footers
- Highlights the sentence being read; tap any sentence to jump to it
- Play/pause, stop, previous/next sentence, seek slider, page, percentage and time left
- Speed from 0.5× to 2.0× using the model's own duration control, so pitch stays natural
- 8 voice packs with 18 English voices (US, British, Scottish), all labelled with their licence
- Voices download in-app (resumable) or import from a `.tar.bz2` file for phones with no internet
- Keeps reading with the screen off, with notification, lock-screen and headset controls
- Pauses for phone calls and when headphones are unplugged
- Resumes each PDF where you left off
- Clear errors for scanned (image-only), password-protected and damaged PDFs

## How it works

```text
PDF ──► PdfTextExtractor   PdfBox-Android, page by page, bounded memory, progress
    ──► PdfTextCleaner     re-flow lines, de-hyphenate, remove headers/footers/page numbers
    ──► SentenceSegmenter  abbreviation-aware split, long sentences capped at 300 chars
    ──► ReaderPlayer
          synth thread:  SpeechNormalizer ─► Phonemizer (espeak-ng) ─► SpeechEngine (sherpa-onnx) ─► PCM
                         runs up to 3 sentences ahead of playback through a bounded channel
          main thread:   PcmAudioOutput (AudioTrack) + position ticker ─► highlighted sentence
    ──► PlaybackService    foreground media service, MediaSession, notification, wake lock
```

| Choice | Why |
|---|---|
| sherpa-onnx + Piper voices (default) | Apache-2.0 runtime with a prebuilt Android AAR. A medium voice is about 64 MB and ran about 12× faster than real time on 2 desktop cores |
| Kokoro-82M (optional pack) | More natural, 11 voices in one 99 MB download, but about 15× slower than Piper: needs a fast phone |
| piper-phonemize (espeak-ng) | sherpa-onnx 2.x no longer bundles espeak. Rule-based pronunciation reads every word; a fixed lexicon silently skips unknown names and jargon |
| One sentence per TTS call | Exact highlighting, instant seeking, and speed or voice changes apply at the current sentence |
| English-only espeak data | About 1 MB instead of 19 MB: other languages' dictionaries are filtered out of the APK at build time |
| SHA-256-pinned native AARs | Gradle downloads sherpa-onnx and piper-phonemize from GitHub Releases and verifies them |

Rejected: Android's built-in `TextToSpeech` (not guaranteed neural or offline) and large models such
as XTTS or Bark (too slow on a phone).

## Project layout

```text
pdf-tts/
├── LICENSE                          GPL-3.0
├── README.md
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties                pdftts.abis: CPU architectures to package
├── gradle/
│   ├── libs.versions.toml           all dependency versions
│   └── wrapper/                     Gradle 8.14.3
├── gradlew, gradlew.bat
├── scripts/
│   └── make_test_pdfs.py            regenerates the PDF test fixtures (reportlab)
└── app/
    ├── build.gradle.kts             fetchNativeLibs task, asset filtering, R8
    ├── proguard-rules.pro           keeps JNI-bound classes in release builds
    ├── libs/                        native AARs, downloaded by Gradle
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   ├── java/io/github/pdftts/
        │   │   ├── PdfTtsApplication.kt         Application + AppContainer (manual DI)
        │   │   ├── data/
        │   │   │   ├── DocumentRepository.kt    current document: open, extract, segment
        │   │   │   └── Settings.kt              voice, speed, last document, reading positions
        │   │   ├── pdf/
        │   │   │   └── PdfTextExtractor.kt      PdfBox-Android extraction and error handling
        │   │   ├── text/
        │   │   │   ├── PdfTextCleaner.kt        line re-flow, de-hyphenation, header removal
        │   │   │   ├── SentenceSegmenter.kt     sentence split, length cap, Segment model
        │   │   │   └── SpeechNormalizer.kt      abbreviations, URLs, citations to speakable text
        │   │   ├── tts/
        │   │   │   ├── VoiceCatalog.kt          voice packs: URLs, speakers, licences
        │   │   │   ├── VoiceRepository.kt       resumable download, import, delete
        │   │   │   ├── VoiceArchiveExtractor.kt safe .tar.bz2 extraction
        │   │   │   ├── EspeakDataInstaller.kt   unpacks English espeak data
        │   │   │   ├── Phonemizer.kt            text to IPA via piper-phonemize
        │   │   │   └── SpeechEngine.kt          sherpa-onnx wrapper for Piper and Kokoro
        │   │   ├── playback/
        │   │   │   ├── ReaderPlayer.kt          synth-to-audio pipeline and controls
        │   │   │   ├── PcmAudioOutput.kt        AudioTrack streaming, audible-sentence tracking
        │   │   │   ├── AudioFocusHelper.kt      pause/resume around calls and other audio
        │   │   │   └── PlaybackService.kt       foreground service, notification, MediaSession
        │   │   └── ui/
        │   │       ├── MainActivity.kt
        │   │       ├── MainViewModel.kt
        │   │       ├── ReaderScreen.kt          text view, progress, transport, voice, speed
        │   │       ├── VoicesScreen.kt          download, import, delete voices
        │   │       └── theme/Theme.kt
        │   └── res/                             vector icons, launcher icon, strings, theme
        └── test/
            ├── java/io/github/pdftts/
            │   ├── text/                        PdfPipelineTest, cleaner, segmenter, normalizer
            │   └── tts/                         archive extractor, voice catalog
            └── resources/pdf/                   two_column_paper.pdf, long_book.pdf, scanned.pdf
```

## Setup

### Requirements

- JDK 17 or newer (Android Studio's bundled JDK works)
- Android SDK Platform 36: Android Studio Narwhal 2025.1.3 or newer, or `sdkmanager "platforms;android-36" "build-tools;36.0.0"`
- Internet for the first build only (Gradle dependencies and the two native AARs from GitHub)

### Build

In Android Studio: open the `pdf-tts` folder, let Gradle sync, then **Run** or
**Build → Build APK(s)**. If sync reports missing `app/libs/*.aar`, run the
`fetchNativeLibs` task once (Gradle panel → app → setup) and sync again.

From the command line:

```bash
git clone https://github.com/n30dyn4m1c/pdf-tts.git
```

```bash
cd pdf-tts
```

Skip this if `ANDROID_HOME` is already set:

```bash
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
```

Release APK (R8-optimized, signed with the debug key so it installs as-is):

```bash
./gradlew assembleRelease
```

Install on a connected phone:

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

Run the unit tests:

```bash
./gradlew testDebugUnitTest
```

### Get a voice (one time)

The APK ships without voice models. Either:

- **In the app:** **Voices** → **Download** (for example Lessac or Ryan), or
- **Offline:** download a pack on a computer, copy it to the phone, then **Voices → Import voice from file…**. Don't extract it first.

```bash
curl -LO https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-lessac-medium.tar.bz2
```

Then: **Open PDF** → **Play**.

## Configuration

### Voice packs

All files are on the sherpa-onnx `tts-models` release:
`https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/<file>`

| Pack | Voice | File | Size | Data licence |
|---|---|---|---|---|
| Lessac (default) | US, female | `vits-piper-en_US-lessac-medium.tar.bz2` | 64 MB | Blizzard 2013, non-commercial |
| Ryan | US, male | `vits-piper-en_US-ryan-medium.tar.bz2` | 64 MB | CC BY-NC-SA 4.0 |
| Kristin | US, female | `vits-piper-en_US-kristin-medium.tar.bz2` | 64 MB | Public domain |
| John | US, male | `vits-piper-en_US-john-medium.tar.bz2` | 64 MB | Public domain |
| Norman | US, male | `vits-piper-en_US-norman-medium.tar.bz2` | 64 MB | Public domain |
| Cori | British, female, high quality | `vits-piper-en_GB-cori-high.tar.bz2` | 110 MB | Public domain |
| Alba | Scottish, female | `vits-piper-en_GB-alba-medium.tar.bz2` | 64 MB | CC BY 4.0 |
| Kokoro | 11 voices, US and British | `kokoro-int8-en-v0_19.tar.bz2` | 99 MB | Apache-2.0 |

To add another sherpa-onnx English Piper voice, add a `piper(...)` entry to `VoiceCatalog.packs`
using the archive's folder name (for example `en_US-amy-medium`).

### Build options

| Setting | Where | Default | Effect |
|---|---|---|---|
| `pdftts.abis` | `gradle.properties` or `-P` | `arm64-v8a,armeabi-v7a,x86_64` | CPU architectures packaged. Release APK is about 42 MB with all three, 19.5 MB with `arm64-v8a` only |
| `signingConfig` | `app/build.gradle.kts` | debug key | Replace with your own keystore before sharing a build |

## Notes

**Limitations**

- Scanned (image-only) PDFs have no text layer: they are detected and reported, but there is no OCR
- Unusual layouts (magazines, text boxes, tables, footnotes) can still read out of order; tables and equations are read as plain text
- espeak-ng rules can mispronounce rare names and acronyms
- Kokoro can't keep up in real time on mid-range phones; use a Piper voice there
- A loaded voice uses about 100–200 MB of native memory; it is freed when the app is idle in the background
- Very large PDFs are fully extracted before playback starts
- Highlighting is per sentence, not per word

**Verification**

The debug and release builds succeed, lint reports no errors, and 30 JVM unit tests pass, including
end-to-end PDF tests on the generated fixtures. The phonemize → sherpa-onnx pipeline was checked on
desktop with the same library versions. The app has not yet been run on a phone or emulator.

**Roadmap**

- On-device OCR for scanned PDFs (Tesseract)
- Start playback while extraction continues; cache extracted text
- Voice downloads via WorkManager
- Media3 `MediaSessionService`, word-level highlighting, PDF outline navigation, sleep timer

## License

This project is licensed under the [GNU General Public License v3.0](LICENSE).
GPL-3.0 matches espeak-ng, which piper-phonemize statically includes. Voice models keep their own
licences, listed above and in the app.

| Component | Licence |
|---|---|
| sherpa-onnx, ONNX Runtime | Apache-2.0, MIT |
| piper-phonemize, espeak-ng | MIT, GPL-3.0 |
| PdfBox-Android, Apache Commons Compress | Apache-2.0 |
| AndroidX, Jetpack Compose, Kotlin coroutines | Apache-2.0 |

## Author

**Neo Malesa** — [n30dyn4m1c](https://github.com/n30dyn4m1c)
