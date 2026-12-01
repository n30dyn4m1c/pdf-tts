# PDF Reader Aloud: offline neural text-to-speech for PDFs on Android

Open a PDF on your phone and listen to it read aloud by a natural-sounding **neural** voice that runs
**entirely on the device**. After a one-time voice download (or a side-loaded file), it needs no
network, no account and no cloud API. Everything is free and open source.

* Kotlin, Jetpack Compose (Material 3), coroutines and Flow; minSdk 26 (Android 8.0), targetSdk 36
* TTS: [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 2.0.3 running Piper and Kokoro voices on ONNX Runtime (CPU)
* Pronunciation: [piper-phonemize](https://github.com/csukuangfj/piper-phonemize), which is espeak-ng based
* PDF text: [PdfBox-Android](https://github.com/TomRoush/PdfBox-Android), a port of Apache PDFBox 2.0
* 8 voice packs with **18 English voices** (US, British and Scottish; male and female)

---

## 1. Architecture overview and TTS recommendation

### Why sherpa-onnx with Piper and Kokoro voices

| Option | Verdict |
|---|---|
| **sherpa-onnx + Piper (VITS) voices** ✅ default | Apache-2.0 runtime. Prebuilt Android AAR. Runs fully offline on the CPU. A Piper "medium" voice is about 64 MB. Fast: I measured a real-time factor of **0.08** on 2 desktop CPU cores, so a phone synthesizes several times faster than it speaks. Good naturalness and many English voices. |
| **sherpa-onnx + Kokoro-82M** ✅ optional | Noticeably more natural, with 11 English voices in one 99 MB download (Apache-2.0). About 15× slower than Piper (measured real-time factor **1.23** on 2 desktop cores), so it needs a recent phone with 4 or more fast cores to keep up. Offered as an opt-in "premium" pack. |
| Android's built-in `TextToSpeech` | Not guaranteed neural or offline. Quality and voices depend on the vendor engine. Rejected. |
| Coqui XTTS, Bark, StyleTTS2 (full) | Too large or slow for real-time use on a phone. Some have non-commercial licences. Rejected. |
| Raw ONNX Runtime + hand-written Piper front-end | Re-implements what sherpa-onnx already does (tokenization, model metadata, batching). More code and more bugs for no gain. |

The voice model, phonemizer data and runtime are all on the device, so after setup the app reads
with **no network at all**. The `INTERNET` permission is used only by the "Download" button on the
Voices screen.

### How it works

```
 PDF (content:// URI)
   │  PdfTextExtractor   – PdfBox-Android, page by page, bounded memory, progress, cancellable
   ▼
 raw text per page
   │  PdfTextCleaner     – un-wraps lines, repairs "hyphen-\nated" words, drops page numbers and
   ▼                       running headers/footers, fixes ligatures and odd spaces
 paragraphs per page
   │  SentenceSegmenter  – abbreviation-aware sentence split; caps very long sentences (≤300 chars)
   ▼
 List<Segment>  ──────────────► UI: tappable text list with the current sentence highlighted
   │
   │  ReaderPlayer (one "session" per play / seek / speed change / voice change)
   │   ┌───────────────────────── dedicated synth thread ─────────────────────────┐
   │   │ SpeechNormalizer ("Dr."→"Doctor", URLs, [12] citations…)                   │
   │   │ → Phonemizer (espeak-ng, text→IPA) → SpeechEngine (sherpa-onnx) → PCM       │
   │   └──────────────── bounded channel: up to 3 sentences ahead ────────────────┘
   │   main thread: PcmAudioOutput (AudioTrack, float PCM, non-blocking writes)
   │                position ticker: playback head vs. per-sentence frame markers
   ▼                → exact "now speaking" index, progress, saved reading position
 PlaybackService – foreground mediaPlayback service, MediaSession (lock screen and headset
                   buttons), notification controls, wake lock, pauses on headphone unplug
```

Key design decisions:

* **The sentence is the unit of work.** Highlighting is exact, seeking is instant, memory and latency
  per TTS call are bounded, and changing the speed or voice takes effect at the current sentence
  instead of after queued audio.
* **Synthesis runs ahead of playback** through a bounded channel, so model latency is hidden and slow
  sentences don't stutter. Synthesis stays on one thread because the engine is not thread-safe. All
  state changes happen on the main thread, so no locks are needed.
* **Speed** uses the model's own duration control (`length_scale`), so the pitch stays natural at
  0.5×–2.0×, unlike speeding up the audio afterwards.
* **App-scoped state.** `AppContainer` holds the document, player and voices. The UI and the
  background service watch the same state, so reading continues with the screen off, and the UI
  picks up again correctly when it is reopened.
* **Atomic, verified installs.** Voice archives are extracted to a temporary folder, checked, then
  renamed into place. Downloads resume over HTTP Range requests. The 18 MB `espeak-ng-data` inside
  each archive is skipped. The app instead ships a single **~1 MB English-only** espeak data set:
  other languages' dictionaries are removed from the APK at build time.
* **Pinned native dependencies.** The two prebuilt AARs (sherpa-onnx and piper-phonemize) are
  downloaded by Gradle from GitHub Releases and **verified against SHA-256 checksums**.

> **Note on sherpa-onnx 2.x:** since version 2.0, sherpa-onnx no longer bundles espeak-ng, and
> English models expect pre-phonemized input (`GenerationConfig.phonemeCodepoints`). This project
> phonemizes with piper-phonemize, which pronounces *every* word (names, jargon). The alternative,
> a fixed lexicon file, silently skips any word it doesn't know.

---

## 2. Project file tree

```
pdf-tts/
├── README.md                         ← this file
├── LICENSE                           ← GPL-3.0
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties                 ← `pdftts.abis` = which CPU architectures to package
├── gradle/
│   ├── libs.versions.toml            ← every dependency version in one place
│   └── wrapper/ (gradle-wrapper.jar, gradle-wrapper.properties)  → Gradle 8.14.3
├── gradlew, gradlew.bat
├── scripts/
│   └── make_test_pdfs.py             ← regenerates the PDF test fixtures (reportlab)
└── app/
    ├── build.gradle.kts              ← fetchNativeLibs (SHA-256-pinned AARs), asset filtering, R8
    ├── proguard-rules.pro            ← keeps JNI-bound classes for release builds
    ├── libs/                         ← sherpa-onnx-2.0.3.aar, piper-phonemize-1.6.1.aar (auto-downloaded)
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   ├── java/io/github/pdftts/
        │   │   ├── PdfTtsApplication.kt      ← Application + AppContainer (manual DI)
        │   │   ├── data/
        │   │   │   ├── DocumentRepository.kt ← open PDF → segments; current document state
        │   │   │   └── Settings.kt           ← voice, speed, last document, per-document position
        │   │   ├── pdf/
        │   │   │   └── PdfTextExtractor.kt   ← PdfBox-Android extraction, errors (password, scanned…)
        │   │   ├── text/
        │   │   │   ├── PdfTextCleaner.kt     ← de-hyphenation, re-flow, header/footer removal
        │   │   │   ├── SentenceSegmenter.kt  ← sentence split + length cap; Segment model
        │   │   │   └── SpeechNormalizer.kt   ← abbreviations, URLs, citations → speakable text
        │   │   ├── tts/
        │   │   │   ├── VoiceCatalog.kt       ← the voice packs (URLs, speakers, licences)
        │   │   │   ├── VoiceRepository.kt    ← resumable download, import from file, delete
        │   │   │   ├── VoiceArchiveExtractor.kt ← safe .tar.bz2 extraction (zip-slip safe)
        │   │   │   ├── EspeakDataInstaller.kt   ← unpacks English espeak data (atomic, versioned)
        │   │   │   ├── Phonemizer.kt         ← text → IPA via piper-phonemize / espeak-ng
        │   │   │   └── SpeechEngine.kt       ← sherpa-onnx OfflineTts wrapper (Piper/Kokoro)
        │   │   ├── playback/
        │   │   │   ├── ReaderPlayer.kt       ← synth→play pipeline, state machine, controls
        │   │   │   ├── PcmAudioOutput.kt     ← AudioTrack streaming + "which sentence is audible"
        │   │   │   ├── AudioFocusHelper.kt   ← pause/resume on calls, navigation prompts
        │   │   │   └── PlaybackService.kt    ← foreground service, notification, MediaSession
        │   │   └── ui/
        │   │       ├── MainActivity.kt       ← single activity; "Open with…"/share intents
        │   │       ├── MainViewModel.kt
        │   │       ├── ReaderScreen.kt       ← text view, progress/seek, transport, voice, speed
        │   │       ├── VoicesScreen.kt       ← download / import / delete voices
        │   │       └── theme/Theme.kt
        │   └── res/  (vector icons, adaptive launcher icon, strings, theme)
        └── test/
            ├── java/io/github/pdftts/
            │   ├── text/PdfPipelineTest.kt       ← real PDFs → PDFBox → clean → segment → normalize
            │   ├── text/PdfTextCleanerTest.kt
            │   ├── text/SentenceSegmenterTest.kt
            │   ├── text/SpeechNormalizerTest.kt
            │   ├── tts/VoiceArchiveExtractorTest.kt
            │   └── tts/VoiceCatalogTest.kt
            └── resources/pdf/ (two_column_paper.pdf, long_book.pdf, scanned.pdf)
```

The full source of every file is in this repository; each file starts with a comment explaining its
role.

---

## 3. Build the APK, step by step

### Prerequisites

* **JDK 17 or newer.** Android Studio's bundled JDK (21) works.
* **Android SDK with Platform 36.** The easiest way is **Android Studio** (Narwhal 2025.1.3 or newer,
  which supports AGP 8.13).
  Without Android Studio: install the command-line tools, then run
  `sdkmanager "platforms;android-36" "build-tools;36.0.0"`.
* Internet access **for the first build only**: Gradle dependencies, plus the two native AARs from
  `github.com`.

### Option A: Android Studio

1. Clone the repository and open the `pdf-tts` folder in Android Studio.
2. Let Gradle sync finish. If Studio reports that `app/libs/*.aar` is missing, run the `fetchNativeLibs`
   task once (Gradle panel → app → Tasks → setup → fetchNativeLibs) and sync again. Any normal build
   also runs it automatically.
3. Plug in a phone with USB debugging enabled and press **Run ▶**, or use
   **Build → Build App Bundle(s)/APK(s) → Build APK(s)**.

### Option B: command line

```bash
git clone <this repo> pdf-tts
```

```bash
cd pdf-tts
```

Point Gradle at your SDK (skip this if `ANDROID_HOME` is already set):

```bash
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
```

Debug APK, using the debug key:

```bash
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

Smaller, optimized release APK (R8). It is signed with the debug key so it installs out of the box:

```bash
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`.

Install it on a connected phone:

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

Run the unit tests:

```bash
./gradlew testDebugUnitTest
```

**APK size.** The default packages arm64-v8a, armeabi-v7a and x86_64 (for the emulator): the release
APK is about **42 MB**. For a phone-only build, set `pdftts.abis=arm64-v8a` in `gradle.properties`,
or pass it on the command line. That gives about **19.5 MB**:

```bash
./gradlew assembleRelease -Ppdftts.abis=arm64-v8a
```

**Publishing.** Before sharing a release build, replace the debug `signingConfig` in
`app/build.gradle.kts` with your own keystore.

### Getting voices onto the phone (one time)

The APK contains no voice models; they would add 64–110 MB each. Pick one of these:

**a) In the app (easiest).** Open the app → **Voices** (microphone icon) → **Download** a voice, for
example *Lessac* or *Ryan*. Downloads resume if interrupted. After that, everything works offline.

**b) Fully offline, without internet on the phone.** On any computer, download a pack archive from the
sherpa-onnx `tts-models` release:

| Voice pack | File (append to `https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/`) | Size |
|---|---|---|
| Lessac (US ♀, recommended) | `vits-piper-en_US-lessac-medium.tar.bz2` | 64 MB |
| Ryan (US ♂, recommended) | `vits-piper-en_US-ryan-medium.tar.bz2` | 64 MB |
| Kristin (US ♀) | `vits-piper-en_US-kristin-medium.tar.bz2` | 64 MB |
| John (US ♂) | `vits-piper-en_US-john-medium.tar.bz2` | 64 MB |
| Norman (US ♂) | `vits-piper-en_US-norman-medium.tar.bz2` | 64 MB |
| Cori (UK ♀, high quality) | `vits-piper-en_GB-cori-high.tar.bz2` | 110 MB |
| Alba (Scottish ♀) | `vits-piper-en_GB-alba-medium.tar.bz2` | 64 MB |
| Kokoro: 11 voices (US/UK ♀♂) | `kokoro-int8-en-v0_19.tar.bz2` | 99 MB |

For example:

```bash
curl -LO https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-lessac-medium.tar.bz2
```

Copy the `.tar.bz2` file to the phone (USB, SD card, or similar), then in the app choose
**Voices → Import voice from file…** and pick it. Don't extract it first; the app does that.

**First run in short:** install the APK → Voices → download or import a voice → back → **Open PDF**
→ **Play**.

### Using the app

* **Open PDF** (folder icon), or use **Open with… / Share** from a file manager or browser.
* The sentence being read is highlighted, and the list follows along. **Tap any sentence** to jump to it.
* The **slider** seeks through the document. The labels show the page, percentage read, and an
  estimate of the time left.
* The controls are **Play/Pause**, **Stop**, **previous and next sentence**, a **voice** picker and a
  **speed** slider (0.5×–2.0×).
* Reading continues with the screen off. You can control it from the notification, the lock screen
  or headset buttons. It pauses for phone calls and when headphones are unplugged.
* Reopening a PDF resumes where you left off (*Continue: …* on the start screen).

### Adding more voices

Any sherpa-onnx English Piper (VITS) model works. Add a `piper(...)` line to `VoiceCatalog.packs` with
the archive's folder name. For example, `en_US-amy-medium` is
`vits-piper-en_US-amy-medium.tar.bz2`. Multi-speaker models such as `vits-piper-en_US-libritts_r-medium`
need a `VoicePack` that lists its `Speaker`s.

---

## 4. Known limitations and next improvements

### Limitations

* **Scanned (image-only) PDFs** have no text layer. The app detects this and says so, but does no OCR.
  If a document mixes text and scanned pages, the scanned pages are skipped with a warning.
* **Layout heuristics are heuristics.** Reading order follows the PDF's content stream, which is right
  for most documents, including typical two-column papers. Unusual layouts can still produce
  out-of-order text: magazines, text boxes, tables, footnotes. Tables and equations are read as plain text.
* **Pronunciation** comes from espeak-ng's rules. It is good, but it can mispronounce rare names and
  acronyms. Numbers and dates are expanded by espeak.
* **Kokoro needs a fast phone.** On mid-range devices it can't keep up in real time, so there are short
  pauses between sentences while it catches up. Piper voices are recommended there.
* **Memory.** A loaded voice uses roughly 100–200 MB of native memory. It is released when the app is
  in the background and idle.
* **Very large PDFs** (thousands of pages) are fully extracted before playback starts. Extraction shows
  progress and is cancellable, but takes a while.
* Highlighting is per sentence, not per word.
* English only, by design: the APK ships only English espeak data.

### Suggested next improvements

1. **On-device OCR** for scanned PDFs, for example Tesseract (Apache-2.0) via tess-two, or the ML Kit
   text-recognition model, which is bundled but not open source.
2. **Start playing while extraction continues**, using page-streaming extraction, plus caching
   extracted text per document.
3. **Download voices with WorkManager** so large downloads survive the app being killed. A pre-download
   SHA-256 check for model archives.
4. **Media3 `MediaSessionService`** for richer Android Auto and Wear support.
5. Per-word highlighting using model durations (sherpa-onnx exposes them for some models).
6. A user pronunciation dictionary, chapter navigation from the PDF outline/bookmarks, and a sleep timer.
7. An instrumented UI test, and a Baseline Profile for faster startup.

---

## 5. Assumptions and open questions

**Assumptions**

* "Offline after setup" allows a **one-time** download of voices. Users with no internet on the phone
  can side-load voices instead (option b above).
* A typical modern phone has an arm64 CPU, Android 8.0 or newer, and enough storage for at least one
  64 MB voice.
* The PDFs have a text layer, as born-digital PDFs do. OCR is out of scope.
* This is a personal reading app, not a store release. Hence the debug-key-signed release build, and
  voices whose **training-data licences are non-commercial** (Lessac, Ryan) are included and labelled
  in the UI.

**Decided**

* **Licence: GPL-3.0** (see [`LICENSE`](LICENSE)). This matches espeak-ng, which piper-phonemize
  statically includes, so the source and the APK are licence-consistent.
* **Personal use only.** That is why the non-commercial voices (Lessac, Ryan) stay in the catalogue,
  with Lessac as the default.

**Open questions**

1. **Bundling a voice in the APK** for zero-setup installs would add about 64 MB. Should one be bundled?
   Today the design keeps the APK small instead.
2. **Distribution channel.** Side-loading is assumed. F-Droid would require building the native AARs
   from source.

## License

This project is licensed under the **GNU General Public License v3.0**; see [`LICENSE`](LICENSE).
It is intended for personal use. Voice models keep their own licences (shown in the app and below).

### Third-party components

| Component | Licence |
|---|---|
| sherpa-onnx, ONNX Runtime | Apache-2.0, MIT |
| piper-phonemize / espeak-ng | MIT / **GPL-3.0** |
| PdfBox-Android (Apache PDFBox port) | Apache-2.0 |
| Apache Commons Compress | Apache-2.0 |
| AndroidX, Jetpack Compose, Kotlin coroutines | Apache-2.0 |
| Piper voice models | MIT code; data licence per voice, shown in the app |
| Kokoro-82M | Apache-2.0 |

---

## 6. Self-check against the success criteria

| Criterion | Status |
|---|---|
| Builds into an installable APK; no paid dependencies or cloud APIs | ✅ `assembleDebug` and `assembleRelease` build cleanly (lint: 0 errors). All dependencies are free and open source; no cloud APIs. |
| PDF text extraction works on typical documents | ✅ PDFBox extraction plus cleanup. End-to-end tests on generated two-column, 40-page and scanned PDFs cover column order, de-hyphenation, header/footer and page-number removal, and scanned-PDF detection. Password-protected and damaged files give clear errors. |
| Fully offline neural TTS with 2–3+ good English voices | ✅ 8 packs and 18 voices. The phonemize → sherpa-onnx pipeline was verified on desktop with the same library versions: Lessac (US) and Cori (UK) Piper voices, and Kokoro. |
| Load PDF → extract → play with controls | ✅ Play/pause, stop, previous/next, seek, speed, voice, progress and time left. Background playback, notification and lock-screen controls. |
| Clean, commented, organized code | ✅ Layered packages (pdf / text / tts / playback / ui / data). Every class documents its role; 30 unit tests. |
| Clear build and setup instructions, including models | ✅ Section 3: online download in the app, or fully offline import. |
| Reasonable size and performance | ✅ APK 19.5 MB (arm64) or 42 MB (3 ABIs). Voices 64–110 MB each. Piper runs ≈12× faster than real time on 2 cores; synthesis runs ahead of playback. |

**Not verified in this environment:** running on a physical device or emulator, because no
hardware-accelerated emulator was available. That covers the Compose UI, AudioTrack streaming, the
foreground service, and PdfBox-Android itself (its desktop counterpart was tested). The native TTS
pipeline was verified on the desktop builds of the same libraries.
