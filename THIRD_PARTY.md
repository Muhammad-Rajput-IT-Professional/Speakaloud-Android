# Third-party components and corresponding source

Speakaloud Android is distributed under **GPL-3.0-or-later**. See [LICENSE](LICENSE). Upstream components retain their own copyrights and licenses.

| Component | Version | License | Source |
| --- | --- | --- | --- |
| sherpa-onnx | 2.0.3 | Apache-2.0 | https://github.com/k2-fsa/sherpa-onnx/tree/v2.0.3 |
| piper-phonemize, JNI/Kotlin frontend | 1.6.1 | GPL-3.0-or-later combined pronunciation runtime | https://github.com/csukuangfj/piper-phonemize/tree/v1.6.1 |
| eSpeak NG used by that runtime | ed530aa113046142eb5115cf2fc9157854d0ffe1 | GPL-3.0-or-later | https://github.com/csukuangfj/espeak-ng/tree/ed530aa113046142eb5115cf2fc9157854d0ffe1 |
| ONNX Runtime, used by sherpa-onnx | As bundled upstream | MIT | https://github.com/microsoft/onnxruntime |
| OkHttp | 4.12.0 | Apache-2.0 | https://github.com/square/okhttp/tree/parent-4.12.0 |
| Okio, Kotlin standard library | Transitive Gradle dependencies | Apache-2.0 | https://github.com/square/okio and https://github.com/JetBrains/kotlin |
| Apache Commons Compress and its Apache Commons dependencies | Compress 1.27.1 | Apache-2.0 | https://commons.apache.org/proper/commons-compress/ |
| PdfBox-Android / Apache PDFBox | Android 2.0.27.0 | Apache-2.0 | https://github.com/TomRoush/PdfBox-Android |
| English MFA acoustic alignment model | 3.0.0 | CC BY 4.0 | https://github.com/MontrealCorpusTools/mfa-models |

The APK includes GPL and Apache license texts and a component notice in `android\app\src\main\assets`.

## Pronunciation-runtime source

Each distributed APK release includes these freely downloadable source archives alongside the APK:

- `piper-phonemize-v1.6.1-source.tar.gz`: unmodified upstream source, including JNI/Kotlin interfaces, CMake files, Android ABI build scripts, and AAR packaging.
- `espeak-ng-ed530aa113046142eb5115cf2fc9157854d0ffe1.zip`: the precise eSpeak NG source archive selected by that runtime's `CMakeLists.txt`. Its SHA-256 is `e4e262cbe34f7fe21f91f1ba3397f2728e1f30eafbae7853f2b753a9ed13f0dd`.

The upstream runtime's `build-android-arm64-v8a.sh`, `build-android-armv7-eabi.sh`, `build-android-x86-64.sh`, `.github` workflows, and `android-aar` project describe rebuilding the native libraries and AAR with the Android NDK and JDK. Its CMake build accepts the eSpeak source ZIP in the source/build directory, avoiding dependence on the source download remaining online. No pronunciation-runtime source modifications are made by this app.

The app's own source and integration/build scripts accompany the same release through the repository tag/source archives. `android\build-apk.ps1` pins the exact upstream AAR checksums used for the APK.

## Bundled offline word timing

The APK includes the unchanged `english-mfa-v3.0.0.tar.bz2` package published at https://github.com/k2-fsa/sherpa-onnx/releases/tag/fa-models. The upstream English MFA acoustic model is from MontrealCorpusTools / Montreal Forced Aligner, licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Source model: https://github.com/MontrealCorpusTools/mfa-models/releases/download/acoustic-english_mfa-v3.0.0/english_mfa.zip. The sherpa-onnx package retains the alignment files and pronunciation dictionary; this app makes no changes to that package. Its accompanying README and metadata are retained on extraction.

The archive is 48,529,641 bytes, SHA-256 `5c9b19a3011306f58838186eae97fdb73b7af562c1a83dae403bffe9aa789a99`. The build script downloads and verifies it before packaging. It is not a voice model, requires no runtime download, and does not send audio or text to a service.

## Separately downloaded voices

Voice models are not bundled in the APK. Their licenses vary; see the retained files in each downloaded model and the upstream model card:

- sherpa-onnx conversions: https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models
- Piper model cards and speaker configuration: https://huggingface.co/rhasspy/piper-voices
- Kokoro: https://huggingface.co/hexgrad/Kokoro-82M
- VCTK 0.92 dataset, University of Edinburgh (CC BY 4.0): https://datashare.ed.ac.uk/handle/10283/3443

Google, Samsung, and other Android speech engines remain installed and managed separately by Android. Edge speech is accessed as a network service, not redistributed.
