package com.cairnlabs.core.smart

/** A Smart feature whose model files are downloaded once, when the owner turns it on (Owner 2026-12-25). Colours need none. */
enum class SmartFeature { PHOTO_SEARCH, FACES, TEXT_READING, SPEECH }

/** Which phone's list: Android's ONNX files, or iPhone's Core ML packages (each in three files) and plain files. */
enum class ModelPlatform { ANDROID, IOS }

/** One model file: its name on the model host and on the phone, its exact size in bytes, and its SHA-256 (lower-case hex). */
class ModelFile(val name: String, val size: Long, val sha256: String, val pieces: List<Long> = listOf(size)) {
    init {
        require(pieces.isNotEmpty() && pieces.all { it > 0 } && pieces.sum() == size) { "the pieces add up to the file" }
    }

    /** Each host piece's first byte in the whole file. */
    val pieceStarts: List<Long> get() = pieces.runningFold(0L) { at, n -> at + n }.dropLast(1)
}

/**
 * The one list of the model files Smart features download (CLAUDE.md rule 3, third exception, decided by Owner
 * 2026-12-25). The app fetches only these files, only from [BASE_URL], only when the owner turns on the feature that
 * needs them (or retries there), and opens a file only once its SHA-256 matches. Nothing about the owner or the vault
 * is in any request. The Doc scan's corner model is not a Smart feature and stays inside the app.
 *
 * Changing a file here means a new release folder on the host (`models-v2/`, …) and a new [BASE_URL]: a file once
 * published never changes, so a phone that has it never fetches it again.
 */
object ModelList {
    /**
     * The one address model files come from (2026-12-25): a public folder, read at its main branch. Every file must
     * match its size and SHA-256 below, so the bytes this app trusts never change under it. Only https. Android's files are in its
     * `android/` folder ([BASE_URL]), iPhone's in `ios/` ([IOS_BASE_URL]). A file over GitHub's 100 MB limit is kept
     * there in pieces (`<name>.part00`, `.part01`, …), joined here and checked as one file.
     */
    private const val HOST = "https://raw.githubusercontent.com/Clever9519/models/main/"

    /** Android's folder on the model host. */
    const val BASE_URL = HOST + "android/"

    /** iPhone's folder on the model host: the Core ML conversions (iosApp/Cairn/Models/README.txt). */
    const val IOS_BASE_URL = HOST + "ios/"

    /** [platform]'s folder on the model host. */
    fun baseOf(platform: ModelPlatform): String = if (platform == ModelPlatform.IOS) IOS_BASE_URL else BASE_URL

    // Photo search: TinyCLIP's two encoders and its merges (assets README of 2026-12-24, now hosted).
    val CLIP_IMAGE = ModelFile("clip_image.onnx", 40_356_733L, "4f30c6fa2aae06f77232bfcc9c55faefb63cd5335693540380d3af16611f9ca3")
    val CLIP_TEXT = ModelFile("clip_text.onnx", 45_054_927L, "6fb33f6e6a2bc4352857d13ed02fb4295f365daf1a3a504aefe885477dc25709")
    val CLIP_BPE = ModelFile("clip_bpe.txt.gz", 1_356_917L, "924691ac288e54409236115652ad4aa250f48203de50a9e4722a6ecd48d6804a")

    // Text in photos and PDFs: PP-OCRv6 small, detector and recogniser.
    val TEXT_DET = ModelFile("text_det.onnx", 2_674_015L, "d1de8192b9c8c0e68a4c341605604b76b7c18d15b0e6167624f49e1e484f7cdb")
    val TEXT_REC = ModelFile("text_rec.onnx", 13_814_888L, "63265309acf16501b70911a08e5cb177b98e405b8c5e5b6b34ebe1721fc841b2")

    // Speech to text: Whisper base.en int8, and its token bytes.
    val WHISPER_ENCODER = ModelFile("whisper_encoder.onnx", 23_201_320L, "6e8001198c490bbae018c0044f630c2915efb826bad957006ce36152d0ab2a10")
    val WHISPER_DECODER = ModelFile("whisper_decoder.onnx", 53_692_803L, "dd4761a3f7add26afda3512abff4706920404c2517e85a9f2ff090b0c0987909")
    val WHISPER_VOCAB = ModelFile("whisper_vocab.bin.gz", 212_494L, "14ac98fcf170405cd1c3e82b6729bd103bd7d21ddb2ffed7c2a6af9a0c533b55")

    // Faces: YuNet finds them, AuraFace (half precision, one joined file) tells people apart.
    val FACE_DETECT = ModelFile("face_detect_yunet.onnx", 232_589L, "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4")
    val FACE_RECOGNIZE = ModelFile(
        "face_recognize_auraface.onnx", 130_399_718L, "2f1bb55fd852fedb992ab44178205053e84a40d5cd322bfe851c5136c399e3ca",
        pieces = listOf(94_371_840L, 36_027_878L),
    )

    private val ANDROID: Map<SmartFeature, List<ModelFile>> = mapOf(
        SmartFeature.PHOTO_SEARCH to listOf(CLIP_IMAGE, CLIP_TEXT, CLIP_BPE),
        SmartFeature.FACES to listOf(FACE_DETECT, FACE_RECOGNIZE),
        SmartFeature.TEXT_READING to listOf(TEXT_DET, TEXT_REC),
        SmartFeature.SPEECH to listOf(WHISPER_ENCODER, WHISPER_DECODER, WHISPER_VOCAB),
    )

    // iPhone (2026-12-25): the same weights converted for Core ML (tools/*_coreml_export.py). A `.mlpackage` is a folder,
    // so each is hosted as its three files, `<Package>.Manifest.json`, `.model.mlmodel` and `.weight.bin`, put back
    // together and compiled on the phone once all three are checked ([IosModelPackages]). The two plain files are
    // Android's `clip_bpe.txt.gz` and `whisper_vocab.bin.gz`, uncompressed.
    val IOS_CLIP_IMAGE_MANIFEST = ModelFile("ClipImage.Manifest.json", 617L, "801f9f94acb77f02ba325c32f7e3549d6dff2d2823643709fdcc2ff459045882")
    val IOS_CLIP_IMAGE_MODEL = ModelFile("ClipImage.model.mlmodel", 149_049L, "ca0b4b380d5e72d5c67c8341285da2eeab710bd0c8902a01f4f1824540657d11")
    val IOS_CLIP_IMAGE_WEIGHTS = ModelFile("ClipImage.weight.bin", 39_908_544L, "f6df4654d8b4f6c4c769e473deba46cdb7df00c8f85865e7ce9fd6040cb4a4d3")
    val IOS_CLIP_TEXT_MANIFEST = ModelFile("ClipText.Manifest.json", 617L, "5f654333edd620f82107b7d42028f733030004869a9aaf8493003197f5ff284b")
    val IOS_CLIP_TEXT_MODEL = ModelFile("ClipText.model.mlmodel", 77_558L, "c73d393256e7a622cf51424202d74cd3ca270253c8234333785a16e6991046b9")
    val IOS_CLIP_TEXT_WEIGHTS = ModelFile("ClipText.weight.bin", 69_933_056L, "c87e320d641f7ae9f888fb142d671f980b97313110ee221a60945b6637d8cc47")
    val IOS_CLIP_BPE = ModelFile("clip_bpe.txt", 3_194_984L, "67603cfda2e032ad77b5f8808af37789d590db664b26df8705d2bf8b3c553fc8")

    val IOS_FACE_DETECT_MANIFEST = ModelFile("FaceDetect.Manifest.json", 617L, "8ae1b218661ae194e8a9390ae233b129fa10b9882301f8bd449f81d9ca609706")
    val IOS_FACE_DETECT_MODEL = ModelFile("FaceDetect.model.mlmodel", 84_284L, "bc93f8966c530cab698e6e1ac8eaf162db0ada3226f37ad160494f8ab89eaa66")
    val IOS_FACE_DETECT_WEIGHTS = ModelFile("FaceDetect.weight.bin", 112_020L, "d6296bc3ae3048bf3815ef7df8ee934fde48018276c0b2278f93ba359556103b")
    val IOS_FACE_RECOGNIZE_MANIFEST = ModelFile("FaceRecognize.Manifest.json", 617L, "3c134220861050e115d2432cb0ed1a594ff15cd32119a96071b4ffcc8b5a0831")
    val IOS_FACE_RECOGNIZE_MODEL = ModelFile("FaceRecognize.model.mlmodel", 278_190L, "a3b5d1eb02bf5e06fed0a467a5a07033a8efd976b19df89895e76415efae1106")
    val IOS_FACE_RECOGNIZE_WEIGHTS = ModelFile("FaceRecognize.weight.bin", 65_347_136L, "b85a3ad6c8a3c6c189d052c46f6ae86f6562faa91535a8a5276aadf703716048")

    val IOS_WHISPER_ENCODER_MANIFEST = ModelFile("WhisperEncoder.Manifest.json", 617L, "2215399ded39a9a884decc4948e60e09b900048cc7b714777aa049561553c6ef")
    val IOS_WHISPER_ENCODER_MODEL = ModelFile("WhisperEncoder.model.mlmodel", 73_247L, "f6d6eb8168319d9b20a759670f11c3faded235110855bdfe411dada99a495ad9")
    val IOS_WHISPER_ENCODER_WEIGHTS = ModelFile("WhisperEncoder.weight.bin", 20_704_000L, "dafc18bbafc7294183199b87874550b0d31fc0c25ffa8cd1eb3102b5f2962ec6")
    val IOS_WHISPER_DECODER_MANIFEST = ModelFile("WhisperDecoder.Manifest.json", 617L, "2e78e37e0807d0d106b4cd70ecb359b09d1f72ebd1cb1a73f1f15ddf71c9ca41")
    val IOS_WHISPER_DECODER_MODEL = ModelFile("WhisperDecoder.model.mlmodel", 125_365L, "a4be0c61e1f5816b709bc49f42b5f386a225d98e89f2ba1108b0d71b8adddbbc")
    val IOS_WHISPER_DECODER_WEIGHTS = ModelFile("WhisperDecoder.weight.bin", 52_348_208L, "eacb891e055f8bc66bb5057312f8c8a985c0b630fd168811e07e85e3d2afa512")
    val IOS_WHISPER_VOCAB = ModelFile("whisper_vocab.bin", 373_066L, "231602116693ea25cb95c3329f62f08dc14f51641fd5fe8184edd50acd4933d5")

    /** Text reading is not offered on iPhone (no text model there yet): it has no files. */
    private val IOS: Map<SmartFeature, List<ModelFile>> = mapOf(
        SmartFeature.PHOTO_SEARCH to listOf(
            IOS_CLIP_IMAGE_MANIFEST, IOS_CLIP_IMAGE_MODEL, IOS_CLIP_IMAGE_WEIGHTS,
            IOS_CLIP_TEXT_MANIFEST, IOS_CLIP_TEXT_MODEL, IOS_CLIP_TEXT_WEIGHTS, IOS_CLIP_BPE,
        ),
        SmartFeature.FACES to listOf(
            IOS_FACE_DETECT_MANIFEST, IOS_FACE_DETECT_MODEL, IOS_FACE_DETECT_WEIGHTS,
            IOS_FACE_RECOGNIZE_MANIFEST, IOS_FACE_RECOGNIZE_MODEL, IOS_FACE_RECOGNIZE_WEIGHTS,
        ),
        SmartFeature.TEXT_READING to emptyList(),
        SmartFeature.SPEECH to listOf(
            IOS_WHISPER_ENCODER_MANIFEST, IOS_WHISPER_ENCODER_MODEL, IOS_WHISPER_ENCODER_WEIGHTS,
            IOS_WHISPER_DECODER_MANIFEST, IOS_WHISPER_DECODER_MODEL, IOS_WHISPER_DECODER_WEIGHTS, IOS_WHISPER_VOCAB,
        ),
    )

    /** The files [feature] needs on [platform]; none for a feature [platform] does not offer. */
    fun files(feature: SmartFeature, platform: ModelPlatform = ModelPlatform.ANDROID): List<ModelFile> =
        (if (platform == ModelPlatform.IOS) IOS else ANDROID).getValue(feature)

    /** Every file of [platform], each once. */
    fun all(platform: ModelPlatform = ModelPlatform.ANDROID): List<ModelFile> =
        SmartFeature.entries.flatMap { files(it, platform) }.distinctBy { it.name }

    /** What [feature] downloads, in bytes. */
    fun bytes(feature: SmartFeature, platform: ModelPlatform = ModelPlatform.ANDROID): Long = files(feature, platform).sumOf { it.size }

    /** The one address of [file] on [platform]: its folder and its name (a single piece). */
    fun addressOf(file: ModelFile, platform: ModelPlatform = ModelPlatform.ANDROID): String = baseOf(platform) + file.name

    /** The address of [file]'s piece [index]: its name alone when it is in one piece, else `<name>.partNN`. */
    fun addressOf(file: ModelFile, index: Int, platform: ModelPlatform = ModelPlatform.ANDROID): String =
        if (file.pieces.size == 1) addressOf(file, platform) else baseOf(platform) + file.name + ".part" + index.toString().padStart(2, '0')

    /** Every address the app may fetch on [platform]: each of its listed files' pieces, and nothing else. */
    fun addresses(platform: ModelPlatform = ModelPlatform.ANDROID): Set<String> =
        all(platform).flatMapTo(HashSet()) { f -> f.pieces.indices.map { addressOf(f, it, platform) } }

    /** "87 MB": whole megabytes of 1,000,000 bytes, rounded to the nearest, never "0 MB" for a file that has bytes. */
    fun megabytes(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        return "${maxOf(1L, (bytes + 500_000L) / 1_000_000L)} MB"
    }
}

/** Where a feature's model files are on this phone. [doneBytes] of [totalBytes] are here (a cut-short file counts). */
data class ModelDownload(val state: State, val doneBytes: Long = 0L, val totalBytes: Long = 0L) {
    enum class State {
        /** Every file is here (its hash is checked once in each process before it is opened). */
        READY,
        /** Not here, or cut short, and nothing is downloading: the owner can start it. */
        MISSING,
        /** Waiting for another feature's download to end. */
        QUEUED,
        DOWNLOADING,
        /** The last try ended in an error, after its retries: the owner can try again. */
        FAILED,
    }

    val ready: Boolean get() = state == State.READY

    /** Downloading or waiting to. */
    val busy: Boolean get() = state == State.DOWNLOADING || state == State.QUEUED

    companion object {
        /** A platform that carries its models: nothing to download. */
        val READY = ModelDownload(State.READY)
    }
}
