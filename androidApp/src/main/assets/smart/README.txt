Smart features' model files are NOT in the app since 2026-12-25 (Owner: "switch now for both android and IOS").
Each feature downloads its files once, when the owner turns it on in Settings > Smart features, from the one address
in shared/src/commonMain/kotlin/com/cairnlabs/core/smart/ModelList.kt (BASE_URL), into the app's private
noBackupFilesDir/models, and opens a file only once its SHA-256 matches (CLAUDE.md rule 3, third exception).
ModelList.kt is the one list of names, sizes and hashes. The files to host (one GitHub release, models-v1) were kept
outside the repo for publishing. Where each came from and how it was made is below; the hashes are the same.
This folder keeps only this README; the licences stay in ../licenses.

Text search models (private gallery 2b; built on Owner's go-ahead of 2026-12-23, awaiting his review).
PP-OCRv6 small, detector and recogniser (Apache-2.0, PaddleOCR; ONNX from RapidOCR's PyPI wheel 3.10.1).
Originals: PP-OCRv6_det_small.onnx 9,929,594 bytes, sha256 090f04abcd9d9a7498bc4ebf677e4cb9bdce1fe4197ddb7e529f1ef44e1ff94f
           PP-OCRv6_rec_small.onnx 21,234,383 bytes, sha256 6f327246b50388f3c176ae304bd95767ea6dc0c9ae92153ef8cbe210b3c14884
Made smaller with onnxruntime.quantization.quantize_dynamic, unsigned 8-bit weights:
text_det.onnx: the whole detector.            sha256 d1de8192b9c8c0e68a4c341605604b76b7c18d15b0e6167624f49e1e484f7cdb
text_rec.onnx: the recogniser's MatMul only.  sha256 63265309acf16501b70911a08e5cb177b98e405b8c5e5b6b34ebe1721fc841b2
Licence and attribution: ../licenses/PP-OCRv6-model-NOTICE.md

Photo search (2026-12-24, Owner's go-ahead): TinyCLIP-ViT-40M-32-Text-19M-LAION400M (MIT, Microsoft), from the
TinyCLIP model zoo's GitHub release, sha256 af5042c3e3662c43573c16113d4a72014cf3aa19267a7a50c4b94be3c4e8366a.
Exported with open_clip 4.3.0 and torch 2.16 to two ONNX graphs that return unit vectors, opset 17, then
onnxruntime.quantization.quantize_dynamic with unsigned 8-bit weights:
clip_image.onnx  sha256 4f30c6fa2aae06f77232bfcc9c55faefb63cd5335693540380d3af16611f9ca3
clip_text.onnx   sha256 6fb33f6e6a2bc4352857d13ed02fb4295f365daf1a3a504aefe885477dc25709
clip_bpe.txt.gz  sha256 924691ac288e54409236115652ad4aa250f48203de50a9e4722a6ecd48d6804a (OpenAI CLIP's merges, MIT)
Licence and attribution: ../licenses/TinyCLIP-NOTICE.md

Speech to text (2026-12-25, Owner's go-ahead): Whisper base.en (OpenAI, MIT), the int8 "quantized" ONNX export of
onnx-community/whisper-base.en, revision 51eefc0af78b103839eda9e7e4f4186acc6517fe, files used as published:
whisper_encoder.onnx  (onnx/encoder_model_quantized.onnx)        sha256 6e8001198c490bbae018c0044f630c2915efb826bad957006ce36152d0ab2a10
whisper_decoder.onnx  (onnx/decoder_model_merged_quantized.onnx) sha256 dd4761a3f7add26afda3512abff4706920404c2517e85a9f2ff090b0c0987909
whisper_vocab.bin.gz  sha256 14ac98fcf170405cd1c3e82b6729bd103bd7d21ddb2ffed7c2a6af9a0c533b55
  Made from the same revision's tokenizer.json and generation_config.json: the mark "cairn/whisper-vocab/1" and a zero
  byte, u32 LE 51864, then for each token id from 0 a u8 length and its bytes (the byte-level BPE string turned back into
  bytes with GPT-2's bytes_to_unicode table; added special tokens 50256 and up: length 0), then u16 LE 90 and the 90
  suppress_tokens as u32 LE; gzip level 9 with mtime 0 (Python's gzip.compress). WhisperVocab.kt reads it.
Licence and attribution: ../licenses/Whisper-NOTICE.md

Group photos by face (2026-12-25, Owner's go-ahead): YuNet finds faces, AuraFace tells people apart.
face_detect_yunet.onnx  OpenCV Zoo's face_detection_yunet_2023mar.onnx (MIT, Shiqi Yu), as published, 232,589 bytes,
  sha256 8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4
face_recognize_auraface.onnx: fal/AuraFace-v1's glintr100.onnx (Apache-2.0, 260,694,151 bytes,
  sha256 a7933ea5330113b01c9b60351d8f4c33003f145d8470ac5f0e52ee2effe25c60) converted to half precision with onnxconverter-common
  float16.convert_float_to_float16(keep_io_types=True), 130,399,718 bytes,
  sha256 2f1bb55fd852fedb992ab44178205053e84a40d5cd322bfe851c5136c399e3ca. Published as one file,
  face_recognize_auraface.onnx (it was kept in two parts in git before 2026-12-25, as GitHub refuses files over 100 MB). Measured against the original: cosine 1.0000.
All are downloaded into the app's private noBackupFilesDir/models before use (ModelFiles.kt, ModelDownloader.kt).
Licence and attribution: ../licenses/AuraFace-NOTICE.md and ../licenses/YuNet-NOTICE.md
