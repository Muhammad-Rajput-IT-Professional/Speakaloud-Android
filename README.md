# Speakaloud Android

A standalone Android phone and tablet reader for PDFs and shared text, with direct PDF highlighting and online or offline speech.

## Install

Download **Speakaloud-Android.apk** from the latest stable [release](https://github.com/Muhammad-Rajput-IT-Professional/Speakaloud-Android/releases/latest), open it on your Android device, and allow installation from the app used to open the APK. Android 8.0 or newer is required. The APK is developer-signed for direct installation; updates install over earlier releases and previews without removing documents, settings or voice downloads.

## Read

- Open a PDF through the app or Android's **Open with** menu. Double-tap a word on the original PDF to start there. Pinch to zoom and drag to scroll.
- Dragging only scrolls/pans the PDF; it never triggers a single-page turn. Use the **page arrows at the bottom edges** to turn pages, or tap the page number in the top bar to jump. **Reading speed** is at the top right beside the voice selector.
- Open **Menu > PDF options** for **Dark PDF**, **Continuous scrolling**, the table of contents and fit-width reset. Dark PDF changes white paper to black and inverts text/colors for contrast without changing the file, word positions or cached page images. Both appearance and scrolling preferences are remembered; continuous mode keeps only nearby page images in memory.
- The main menu shows only document/library navigation, PDF options when a PDF is open, and Tools. Voice and speed controls stay in the top bar rather than being duplicated in the menu; note saving appears in Tools only while editing notes.
- Pages turn automatically while reading. Speech reflows printed lines and prepares the next two pages and their audio without blocking on a full current-page buffer.
- One compact bottom row centers Play/Pause between previous paragraph/sentence and next sentence/paragraph controls, with PDF page arrows at the outer left and right edges. The tappable PDF page number is in the top bar; there is no separate Stop button. Previous controls jump to the preceding sentence or paragraph and do nothing at the first one. Long-press an icon for its label. PDF paragraph navigation uses blank lines, larger line spacing and first-line indentation, not ordinary printed line wraps.
- Skipping and double-tapping seek through already-prepared audio using word timings, including prepared upcoming pages. Recent clips are retained for backward jumps and deleted when the reading session ends; voice, speed and pronunciation changes cannot reuse incompatible audio. Unprepared distant jumps generate from the target chunk instead of repeating all preceding text, while preserving compatible upcoming-page preparation.
- Edge audio is prepared independently for each of those three pages, so a slow request or reconnect cannot block the other pages. Lookahead includes the audio still playing and rolls forward at each page turn; local model synthesis remains serialized.
- Piper and Kokoro highlight individual words using offline acoustic alignment. Installed Android engines, including Samsung, use the same local alignment for English speech when their native timings are missing or sentence-level. Very short or unresolved audio uses estimated phoneme-weighted word timing. The approximately 49 MB English alignment package is included in the APK and installed locally on first use; voice models still download separately.
- For English voices, Arabic script and detected legacy Arabic-font fragments are excluded without removing the English translation. Scanned/image-only pages need OCR.
- English PDF speech folds Latin diacritics and ligatures to ordinary letters (for example, `ḥ` to `h`, `ā` to `a`), while preserving the original PDF and highlight positions. Other voice languages retain their accents.
- Edge reconnects automatically after temporary connection loss, with up to three cancellation-aware retries. Incomplete audio is discarded before retrying; permanent service or certificate errors are not bypassed.
- English PDF reading skips stray symbols from damaged Arabic font encodings, including tiny Unicode maps and accidental Latin-looking glyph pairs. Genuine English punctuation and hashtags remain readable; the original PDF is unchanged.
- Mixed English/Arabic lines retain per-word English geometry even when PDF extraction reorders the Arabic. Highlights use one translucent overlay so overlapping text boxes cannot build up into opaque orange.
- Highlight bounds include the actual font outlines, so digits, accents and descenders are not clipped by underestimated PDF font-height metadata. Glyph geometry is cached per page and follows crop/rotation and zoom transforms.
- On phones and short windows, voice filters and model controls scroll independently while the voice list retains most of the available space. Selecting a provider that does not report gender (such as installed Samsung/Google engines) clears unsupported gender filters instead of hiding its voices.
- Voice selection is saved by both engine and voice ID, so identical Google and Samsung voice IDs cannot select or check the wrong provider after reopening the app.
- Use Android's **Share** or selected-text **Speakaloud** action to send text into Speakaloud.
- Notes, reading positions and pronunciation rules are saved locally. Playback audio is temporary.
- Share a webpage link from Firefox or another browser to import its article into Notes, ready to read aloud. The importer keeps headings and paragraphs while removing common navigation, adverts and related-story sections. If direct loading is blocked or needs JavaScript, it tries Android's webpage renderer. Sites that still block access or require sign-in may need you to select and share their text instead. Failed imports leave your current note unchanged.

## Library and pronunciation

Open **Menu > Library** to reopen a document or saved note. Use its **X** to remove one item, or **Clear library** to remove all listed items. Both require confirmation. Only app-owned library copies and their saved reading positions are removed; your original files, current note draft and voice models are kept.

Open **Menu > Tools > Pronunciation rules**. Each custom rule has **Detected text** on the left and **Speak as** on the right, with an individual **Regex** checkbox on the detection side. For example, enter `PBUH` on the left and `Peace Be Upon Him` on the right. Leave Regex off for a literal whole-word/phrase match, or enable it for patterns such as `\bP\.?B\.?U\.?H\b\.?`, matching both `PBUH` and `P.B.U.H.`. Both modes ignore case. **Speak as** is always plain text, not a regex replacement expression; leave it empty to skip a match.

**Also apply built-in rules** controls only the bundled abbreviation and citation-cleanup rules. **Your custom rules always remain active**, even when this switch is off. Custom rules run first, top to bottom, so a custom abbreviation expansion takes precedence over the same built-in abbreviation. Existing custom rules are retained as literal rules.

Each rule's **Test** button opens an empty text box for typing or pasting any sample. It previews **only that rule**, including unsaved edits, without other custom or built-in rules. The result shows exactly what will be spoken, or that nothing remains to speak. **Play** reads that result in the selected voice at the selected speed; **Stop** ends the test. **Back** returns to the unchanged rule editor. Save commits the rules; Cancel keeps your previous settings.

## Voices

Open **Voice & language** at the top right. Filter by provider, language/locale or gender, and search by voice name or quality. Tap a voice to select it; the picker stays open.

**Test voice** plays a fixed English sample at normal speed without moving your document cursor. Local previews download the selected model if needed. **Stop test** or **Done** stops preview playback.

| Provider | Availability |
| --- | --- |
| Edge | Cloud voices; internet required. Reading text or the preview sample is sent to Microsoft's speech service. No personal API key is required. |
| Google / Samsung / other installed Android engines | Installed, non-network voices exposed by the engine. Availability depends on the device and downloaded Android language data. Gender is shown as "Not provided" when Android supplies no gender metadata. |
| Kokoro | Eight English voices sharing one approximately 320 MB download; subsequent synthesis is offline. |
| Piper | 137 English choices: six existing Compact INT8 options, 22 full-precision Medium/High variants, and 109 speakers in one VCTK Medium pack. Downloads range from approximately 21 MB to 116 MB. |

Piper's **Low**, **Medium**, and **High** describe the upstream model quality tier. **Compact INT8** saves storage and computation; **Full quality** uses the unquantized model. High-quality models generally need more CPU and storage, and each voice's recording/training quality still matters. Search `High` to find the four High-tier choices. Existing compact selections and downloads are retained.

Lookahead is bounded to the current page and two upcoming pages. Very large High-quality models at fast reading speeds can still generate slower than playback on some devices; buffering cannot remove that hardware throughput limit.

**Delete voice model** removes only the selected model download. Kokoro and VCTK speakers share model files, so the confirmation explains that deleting their bundle affects all voices sharing it. **Delete all local models** removes Piper/Kokoro downloads and shared pronunciation data. PDFs, notes, settings, and Android-managed voices are preserved. Deleted models remain in the catalog and can be downloaded again.

## Build and test on Windows

1. Install Android Studio with Android SDK Platform 35 and Build Tools 35.0.0, plus JDK 21.
2. Clone this repository and open its `android` directory in Android Studio.
3. From the repository root, run:

```powershell
.\android\build-apk.ps1
```

The script downloads checksum-pinned speech-runtime AARs and the bundled English MFA v3.0.0 alignment archive, builds the APK, runs unit tests and Android lint, and exports `dist\Speakaloud-Android.apk`. SDKs, model downloads, AARs, private signing keys, and build outputs are not committed.

On Windows ARM64, Robolectric's Windows native libraries require an **x64 JDK 21** for tests. Set `SPEAKALOUD_TEST_JAVA_HOME` to that JDK's directory; the script also detects `%LOCALAPPDATA%\Speakaloud\android-tools\test-jdk`. The main Gradle JVM can remain ARM64. `JAVA_HOME` and `ANDROID_HOME` can be set for non-default installations.

The Gradle wrapper can also run `assembleDebug`, `testDebugUnitTest`, and `lintDebug` from `android` after the runtime AARs have been prepared by the script. Generated outputs are placed beneath the user's Gradle home to avoid cloud-sync locks when it shares the checkout's drive. Otherwise, standard project build directories are used because Android's test tasks require same-drive paths.

Builds made with a different signing key cannot update an existing installation in place. Keep your signing key stable when distributing your own builds.

## Components and model sources

The Android source is distributed under GPL-3.0-or-later together with the GPL pronunciation runtime. See `LICENSE` in the repository root and `app\src\main\assets\third_party_notices.txt` in the Android project for component source and license information.

Piper conversions are pinned by size and SHA-256 from the [sherpa-onnx TTS model release](https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models). Upstream voice documentation and model cards are available in [Piper voices](https://huggingface.co/rhasspy/piper-voices). The 109 VCTK speaker indices follow the [published model configuration](https://huggingface.co/rhasspy/piper-voices/blob/main/en/en_GB/vctk/medium/en_GB-vctk-medium.onnx.json), not numeric speaker-name order. VCTK dataset: [University of Edinburgh, CC BY 4.0](https://datashare.ed.ac.uk/handle/10283/3443). Models are downloaded separately and retain their accompanying license files.

Offline word timing uses the bundled, unchanged [English MFA v3.0.0 acoustic alignment package](https://github.com/k2-fsa/sherpa-onnx/releases/tag/fa-models), from [MontrealCorpusTools/mfa-models](https://github.com/MontrealCorpusTools/mfa-models), under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Its archive SHA-256 is `5c9b19a3011306f58838186eae97fdb73b7af562c1a83dae403bffe9aa789a99`. The build script downloads it for APK packaging; the archive itself is not committed. Alignment runs entirely on-device.

This repository contains only the Android application, not personal documents, notes or downloaded voice models.
