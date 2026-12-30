# PP-OCRv6 small for iPhone: licence and notice

`TextFind` and `TextRead` (each a Core ML package in three files) are PP-OCRv6 small, the detection and recognition
models of PaddleOCR. Copyright (c) 2016 PaddlePaddle Authors and the applicable PaddleOCR rights holders. Licensed under
the Apache License, Version 2.0; its text is in `Apache-2.0.txt`.

Sources: https://github.com/PaddlePaddle/PaddleOCR (LICENSE: Apache 2.0) and the ONNX files as packaged by RapidOCR,
https://github.com/RapidAI/RapidOCR (python/MODEL_LICENSES.md: every registered model, PP-OCRv6 det and rec small among
them, under the same Apache 2.0 terms).

Changes: converted from `text_det.onnx` (SHA-256 d1de8192b9c8c0e68a4c341605604b76b7c18d15b0e6167624f49e1e484f7cdb) and
`text_rec.onnx` (SHA-256 63265309acf16501b70911a08e5cb177b98e405b8c5e5b6b34ebe1721fc841b2) to Core ML by Cairn's
`tools/text_coreml_export.py`: the same weights with the same 8-bit codes, the rest in half precision, fixed picture
sizes with masking, no training. Not made or endorsed by Baidu, PaddlePaddle or RapidOCR. Provided "as is", without
warranties of any kind.
