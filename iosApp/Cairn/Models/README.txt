The iPhone app's models (2026-12-25).

Corners.mlmodel: the Doc scan's page-corner model, in the app and compiled by Xcode (P33.23, tools/make_corners_mlmodel.py).
It is not a Smart feature and stays here.

The Smart features' models are NOT in the app (Owner 2026-12-25: "switch now for both android and IOS"). Each is
downloaded once, when the owner turns its feature on after a question with its size, from the model host at one fixed
commit, folder ios/ (ModelList.IOS_BASE_URL, the one address, in
shared/src/commonMain/kotlin/com/cairnlabs/core/smart/ModelList.kt). Each file is checked against the SHA-256 below before
it is used; a file that does not match is deleted, never opened (CLAUDE.md rule 3, third exception). A Core ML package
(.mlpackage, a folder) is hosted as its three files, <Package>.Manifest.json, <Package>.model.mlmodel and
<Package>.weight.bin; the phone puts them back as <Package>.mlpackage/Manifest.json, Data/com.apple.CoreML/model.mlmodel
and Data/com.apple.CoreML/weights/weight.bin (the paths its Manifest.json names), compiles it with Core ML, and keeps
only the compiled model, in Application Support/models, marked "do not back up" (IosModelDownloader, IosModelFiles.kt).
Photo search 113 MB, faces 66 MB, speech to text 74 MB. Text reading has no iPhone model and is not offered.

Photo search: ClipImage, ClipText. TinyCLIP ViT-40M/32 with its 19M text half (MIT licence, docs/licenses/
TinyCLIP-NOTICE.md), the same weights as Android's clip_image.onnx and clip_text.onnx, converted for Core ML (Apple's
own, part of iOS; runs on the Neural Engine) by tools/clip_coreml_export.py: float16, weights int8 per channel, the text
half's token table kept float16. Inputs: `pixels` float32 1x3x224x224 (CLIP's mean and deviation, as ClipImage.prepare);
`tokens` int32 1x77. Output: `embedding`, a unit vector of 512.
Same model id as Android (tinyclip-vit40m32-t19m-laion400m-int8-r1), so photos read on either phone are not read again:
checked on the desktop with the same weights, int8 per channel and float16 input, the image vectors come within cosine
0.95 (mean 0.98) of Android's, and photos read on iPhone gave the same matches as Android's on all 117 picture and word
pairs tried. Not yet run on an iPhone.
clip_bpe.txt: the tokenizer's word list, the same as Android's clip_bpe.txt.gz, uncompressed.

Speech to text: WhisperEncoder (mel float32 1x80x3000 -> hidden 1x1500x512) and WhisperDecoder (tokens int32 1x224,
filled from the start and padded after, hidden, last int32 1 -> logits of that place 1x51864; causal, so the padding never
changes it), from openai/whisper-base.en (MIT) by tools/whisper_coreml_export.py: float16, weights int8 per channel. On
the 20 LibriSpeech test clips the same weights at full precision had 9.4% word errors against Android's int8 ONNX 9.8%, so
the transcripts count as Android's (same model id).
whisper_vocab.bin: the token bytes, the same as Android's whisper_vocab.bin.gz, uncompressed.

Faces: FaceRecognize (AuraFace, Apache 2.0; input `data` float32 1x3x112x112 RGB (x-127.5)/127.5, output `embedding`
512) with weights int8 per channel: against full precision, cosine at least 0.9994 on 40 test crops (Android's half
precision: 1.0000), so face vectors count as Android's. FaceDetect (YuNet 2023mar, MIT; input `input` 1x3x640x640,
outputs cls/obj/bbox/kps at strides 8, 16, 32, as Android's ONNX). Both from the same ONNX files through onnx2torch by
tools/face_coreml_export.py. Not yet run on an iPhone.

The hosted files (name, bytes, SHA-256):
ClipImage.Manifest.json         617 801f9f94acb77f02ba325c32f7e3549d6dff2d2823643709fdcc2ff459045882
ClipImage.model.mlmodel      149049 ca0b4b380d5e72d5c67c8341285da2eeab710bd0c8902a01f4f1824540657d11
ClipImage.weight.bin       39908544 f6df4654d8b4f6c4c769e473deba46cdb7df00c8f85865e7ce9fd6040cb4a4d3
ClipText.Manifest.json          617 5f654333edd620f82107b7d42028f733030004869a9aaf8493003197f5ff284b
ClipText.model.mlmodel        77558 c73d393256e7a622cf51424202d74cd3ca270253c8234333785a16e6991046b9
ClipText.weight.bin        69933056 c87e320d641f7ae9f888fb142d671f980b97313110ee221a60945b6637d8cc47
clip_bpe.txt                3194984 67603cfda2e032ad77b5f8808af37789d590db664b26df8705d2bf8b3c553fc8
FaceDetect.Manifest.json        617 8ae1b218661ae194e8a9390ae233b129fa10b9882301f8bd449f81d9ca609706
FaceDetect.model.mlmodel      84284 bc93f8966c530cab698e6e1ac8eaf162db0ada3226f37ad160494f8ab89eaa66
FaceDetect.weight.bin        112020 d6296bc3ae3048bf3815ef7df8ee934fde48018276c0b2278f93ba359556103b
FaceRecognize.Manifest.json     617 3c134220861050e115d2432cb0ed1a594ff15cd32119a96071b4ffcc8b5a0831
FaceRecognize.model.mlmodel  278190 a3b5d1eb02bf5e06fed0a467a5a07033a8efd976b19df89895e76415efae1106
FaceRecognize.weight.bin   65347136 b85a3ad6c8a3c6c189d052c46f6ae86f6562faa91535a8a5276aadf703716048
WhisperEncoder.Manifest.json    617 2215399ded39a9a884decc4948e60e09b900048cc7b714777aa049561553c6ef
WhisperEncoder.model.mlmodel  73247 f6d6eb8168319d9b20a759670f11c3faded235110855bdfe411dada99a495ad9
WhisperEncoder.weight.bin  20704000 dafc18bbafc7294183199b87874550b0d31fc0c25ffa8cd1eb3102b5f2962ec6
WhisperDecoder.Manifest.json    617 2e78e37e0807d0d106b4cd70ecb359b09d1f72ebd1cb1a73f1f15ddf71c9ca41
WhisperDecoder.model.mlmodel 125365 a4be0c61e1f5816b709bc49f42b5f386a225d98e89f2ba1108b0d71b8adddbbc
WhisperDecoder.weight.bin  52348208 eacb891e055f8bc66bb5057312f8c8a985c0b630fd168811e07e85e3d2afa512
whisper_vocab.bin            373066 231602116693ea25cb95c3329f62f08dc14f51641fd5fe8184edd50acd4933d5
