# Voice dependency provenance

This integration uses local speech recognition. Microphone samples remain in memory on the device; only recognized conversation text is passed to the configured reply model. This file records the exact artifacts and does not change the project's MIT license.

## sherpa-onnx 1.13.8

- Upstream: https://github.com/k2-fsa/sherpa-onnx/tree/v1.13.8
- Code license: Apache-2.0, https://github.com/k2-fsa/sherpa-onnx/blob/v1.13.8/LICENSE
- Artifact: https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.8/sherpa-onnx-1.13.8.aar
- Size: 50,129,134 bytes
- SHA256: `633c24321e06b1fe79feafa03ea16cbc0f8a286641e2da3559bac91bdb13bd96`
- All arm64 ELF LOAD segments were inspected with `readelf -lW` and have `0x4000` alignment. The private test APK passed `zipalign -c -P 16 4`; future builds must recheck the packaged artifact.
- ONNX Runtime is an MIT-licensed dependency: https://github.com/microsoft/onnxruntime/blob/main/LICENSE
- License texts are retained in the packaged `voice/licenses/` assets: Apache-2.0, ONNX Runtime MIT, and eSpeak NG GPL-3.0. Retaining notices alone does not complete public distribution obligations for the full AAR.

### Distribution limitation of this full AAR

The official full AAR contains TTS implementations even though this application uses only its ASR APIs. The upstream 1.13.8 build enables TTS by default and statically links eSpeak NG from commit `ed530aa113046142eb5115cf2fc9157854d0ffe1`, whose `COPYING` is GPL-3.0. Thus **the complete AAR must not be described as Apache-2.0 only**.

- Build definition: https://github.com/k2-fsa/sherpa-onnx/blob/v1.13.8/cmake/espeak-ng-for-piper.cmake
- eSpeak NG license: https://github.com/csukuangfj/espeak-ng/blob/ed530aa113046142eb5115cf2fc9157854d0ffe1/COPYING

This candidate is for private local development and device testing. Before a public release, produce and verify an ASR-only Android artifact with `SHERPA_ONNX_ENABLE_TTS=OFF`, or complete the applicable distribution/license obligations. Merely not invoking TTS or removing unused Java classes does not remove statically linked native code. No public-release permission or relicensing is implied by this implementation.

## Small bilingual streaming Zipformer int8

- Model family: `sherpa-onnx-streaming-zipformer-small-bilingual-zh-en-2023-02-16`
- Documentation: https://k2-fsa.github.io/sherpa/onnx/pretrained_models/online-transducer/zipformer-transducer-models.html
- Download: https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-streaming-zipformer-small-bilingual-zh-en-2023-02-16.tar.bz2
- Archive size: 458,187,351 bytes
- Archive SHA256: `2b7c63322b32e5e0f2526043a1103366119ca58dd615cd7105a37c01db9553d7`
- Model card license: Apache-2.0, https://huggingface.co/csukuangfj/k2fsa-zipformer-bilingual-zh-en-t
- Original model card also declares Apache-2.0: https://huggingface.co/pfluo/k2fsa-zipformer-chinese-english-mixed

Only these four inference files are packaged under `app/src/main/assets/voice/asr/`:

| File | Bytes | SHA256 |
| --- | ---: | --- |
| `encoder-epoch-99-avg-1.int8.onnx` | 42,980,793 | `db6f51551762e40e549166fe041ea3e45464370b595e9ad23f06478ec3794fbb` |
| `decoder-epoch-99-avg-1.int8.onnx` | 3,486,740 | `4b618d383af304cfae281dbf0a53e8bf442c2f0502256cd5694bd6567ebdd834` |
| `joiner-epoch-99-avg-1.int8.onnx` | 3,228,485 | `bdda356d6f9b8c2d7cee9ee0e26075fa537490f7fd06520be408d287073667b9` |
| `tokens.txt` | 56,317 | `a8e0e4ec53810e433789b54a5c0134a7eaa2ffca595a6334d54c00da858841d3` |

Upstream public `test_wavs/0.wav` is retained only in instrumentation-test assets as `voice/fixture-0.wav`; it is mono PCM16 16 kHz, 321,744 bytes, SHA256 `7d93384ca14702cc584a7a33fe2fed92e89e708549161cb12ea38c916882103b`. It is not a user recording. The test decodes that fixture without opening a microphone.

## System text-to-speech

Speech output uses an installed Android TTS engine only after successful initialization and selection of an offline Chinese voice. Engine presence alone does not prove Chinese support. No third-party TTS package is redistributed here, and no remote voice is selected automatically. Voice quality and recognition latency require real-device acceptance.

## Chinese local keyword spotting (KWS)

The optional, explicitly enabled wake detector uses an independent 3.3M Chinese KWS model, not the conversational ASR model. It retains only bounded PCM frames in memory; neither audio nor decoded wake content is uploaded. Its only configured keyword is `p í z ǎi @皮崽` (UTF-8, one line). Acoustic false accepts, missed detections, standby power consumption and OEM audio concurrency behavior still require device acceptance.

- Model: `sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01`
- Official documentation: https://k2-fsa.github.io/sherpa/onnx/kws/pretrained_models/index.html
- Original author model card: https://modelscope.cn/models/pkufool/sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01/summary
- License evidence: the original author's ModelScope metadata reports `Apache License 2.0`: https://modelscope.cn/api/v1/models/pkufool/sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01
- Download: https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01.tar.bz2
- Archive size: 32,654,866 bytes; SHA256: `b2f7c89690dc8ce4c6ed6afeab7cd800c36ad1421fb6b6302b4a4b194cf7f35f`
- Official archive checksum list: https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/checksum.txt
- Kotlin API is pinned to the already bundled 1.13.8 AAR: https://github.com/k2-fsa/sherpa-onnx/blob/v1.13.8/sherpa-onnx/kotlin-api/KeywordSpotter.kt

Only the following four inference files are extracted from that exact official archive into `app/src/main/assets/voice/kws/`. They total 5,025,604 bytes. Files from the author's original hosting are not mixed with the updated GitHub ONNX export; archive file hashes below are the pinned inference provenance.

| File | Bytes | SHA256 |
| --- | ---: | --- |
| `encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx` | 4,777,666 | `dd784973fc9d2fabb3b800d6dcd20fc3b0ca84f8e2415afe54b032878e447f4d` |
| `decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx` | 181,069 | `ed83454004d5bd16d831eaf00adcd181ed7734886aab6ef440f3ffa5aa3cfe3b` |
| `joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx` | 65,242 | `f79760052b87239e325f0567c752ad3130b30d92effb847d4307743c20c59a24` |
| `tokens.txt` | 1,627 | `72316508d9119696145abc6f1f8cdc46287535c34e5ce7e595f845cb1499cf2e` |

The application-authored `keywords.txt` is 19 bytes, SHA256 `4c4dad9f5b938f356ecf2698fbddfbf818d646c174b3f4d614677c2224c274e1`. Its tone-bearing initial/final tokens `p`, `í`, `z`, `ǎi` are all present in the pinned vocabulary. Asset byte lengths, hashes and keyword/vocabulary compatibility are checked before creating any KWS native object. The existing full-AAR public-distribution limitation above remains unchanged.

The same checksum-verified official archive's public `test_wavs/3.wav` is retained only in instrumentation-test assets as `voice/kws/fixture-3.wav`: 257,006 bytes, SHA256 `710e79fb3450042be50bb2f6432a2a549b53577aea041a577e53a926fcabb614`, mono PCM16 16 kHz (128,481 samples). The upstream documentation records the expected keywords `文森特卡索` and `法国`. The no-recording native test adds only those fixture phrases to its test stream; the production detector's sole phrase remains `皮崽`. Neither public-fixture success nor silence processing establishes real-world Pizai wake accuracy. This test is not run by attaching a device during the current task.
