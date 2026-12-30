package com.cairnlabs.core.smart.photo

import com.cairnlabs.core.crypto.UseGuard
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import platform.CoreML.MLComputeUnitsAll
import platform.CoreML.MLDictionaryFeatureProvider
import platform.CoreML.MLFeatureProviderProtocol
import platform.CoreML.MLModel
import platform.CoreML.MLModelConfiguration
import platform.CoreML.MLMultiArray
import platform.CoreML.MLMultiArrayDataType
import platform.CoreML.MLMultiArrayDataTypeFloat32
import platform.CoreML.MLMultiArrayDataTypeInt32
import platform.CoreML.create
import platform.Foundation.NSError
import platform.Foundation.NSNumber
import platform.Foundation.NSURL

/**
 * Photo search's two encoders on iPhone, on Core ML (part of iOS; Owner 2026-12-25: "Which ever is faster we want
 * that"), as Android's `AndroidClipModels` on ONNX Runtime. `ClipImage.mlpackage` and `ClipText.mlpackage` are
 * downloaded once when the owner turns photo search on and compiled on the phone (`IosModelDownloader`, Owner
 * 2026-12-25): the same TinyCLIP weights as Android's, so they keep Android's model id (`PHOTO_MODEL_ID`) and a restored
 * or synced vault's vectors stay valid. Core ML chooses where they run (`MLComputeUnitsAll`: the Neural Engine where it can, which is
 * faster and cooler than the CPU).
 *
 * The image half loads on first use; the text half only when a search needs it, and [closeText] lets go of it, so
 * reading photos keeps one model in memory. One picture or one row of words at a time. Every run is in its own
 * autorelease pool, so Core ML's buffers for it go at once. The pixels are the caller's, which zeroes them
 * (`PhotoSearchModel`); the copy of the typed words' tokens made here is zeroed after use. Core ML's own copies of an
 * input (converted to float16 for the Neural Engine) are inside Core ML and cannot be reached to zero.
 *
 * Any thread; one run at a time.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class IosClipModels private constructor() : ClipModels {
    private val guard = UseGuard()
    private var imageModel: MLModel? = null
    private var textModel: MLModel? = null

    /**
     * The downloaded and compiled model [name]; throws [com.cairnlabs.core.smart.ModelNotLoaded] while it is not downloaded
     * or when Core ML cannot load it, as Android's session does, so a failed load is never taken for a photo that could
     * not be read. Looked up at each load, so a model downloaded after the app started is found.
     */
    private fun load(name: String): MLModel {
        val url = modelUrl(name) ?: throw com.cairnlabs.core.smart.ModelNotLoaded()
        return load(url)
    }

    private fun load(url: NSURL): MLModel = autoreleasepool {
        val configuration = MLModelConfiguration()
        configuration.computeUnits = MLComputeUnitsAll
        memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            MLModel.modelWithContentsOfURL(url, configuration, err.ptr)
        } ?: throw com.cairnlabs.core.smart.ModelNotLoaded()
    }

    override fun image(pixels: FloatArray): FloatArray = guard.exclusive {
        require(pixels.size == 3 * ClipModels.IMAGE_SIDE * ClipModels.IMAGE_SIDE) { "not a 224 square" }
        val model = imageModel ?: load(IMAGE_MODEL).also { imageModel = it }
        pixels.usePinned { pin -> predict(model, IMAGE_INPUT, pin.addressOf(0), IMAGE_SHAPE, IMAGE_STRIDES, MLMultiArrayDataTypeFloat32) }
    }

    override fun text(tokens: List<IntArray>): List<FloatArray> {
        if (tokens.isEmpty()) return emptyList()
        return guard.exclusive {
            val model = textModel ?: load(TEXT_MODEL).also { textModel = it }
            val row = IntArray(ClipTokenizer.CONTEXT)
            try {
                tokens.map { t ->
                    row.fill(0)
                    t.copyInto(row, endIndex = minOf(t.size, ClipTokenizer.CONTEXT))
                    row.usePinned { pin -> predict(model, TEXT_INPUT, pin.addressOf(0), TEXT_SHAPE, TEXT_STRIDES, MLMultiArrayDataTypeInt32) }
                }
            } finally {
                row.fill(0)
            }
        }
    }

    /**
     * One run over [data] (pinned by the caller for the whole run), seen by Core ML in place as a C-ordered array of
     * [shape]: its `embedding`, made a unit vector again (the model gives float16). Throws when Core ML refuses.
     */
    private fun predict(
        model: MLModel,
        input: String,
        data: COpaquePointer,
        shape: List<NSNumber>,
        strides: List<NSNumber>,
        type: MLMultiArrayDataType,
    ): FloatArray = autoreleasepool {
        memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            // No deallocator: the memory is the caller's Kotlin array, never Core ML's to free.
            val array = MLMultiArray.create(data, shape, type, strides, { _ -> }, err.ptr)
                ?: throw IllegalStateException("Core ML refused the input")
            val features = MLDictionaryFeatureProvider(mapOf<Any?, Any?>(input to array), err.ptr)
            val result = model.predictionFromFeatures(features, err.ptr) ?: throw IllegalStateException("Core ML could not run")
            embedding(result) ?: throw IllegalStateException("no embedding")
        }
    }

    /**
     * The 512 numbers of [result], whatever their element type and strides, Core ML's own array of them zeroed
     * ([com.cairnlabs.core.smart.IosCoreMl.read]): they say what is in a photo, or what was searched for.
     */
    private fun embedding(result: MLFeatureProviderProtocol): FloatArray? {
        val v = com.cairnlabs.core.smart.IosCoreMl.read(result, OUTPUT, ClipModels.DIM) ?: return null
        if (v.any { !it.isFinite() }) {
            v.fill(0f)
            return null
        }
        return PhotoVector.normalise(v)
    }

    /** Reading has nothing left: the image encoder goes, the text encoder stays for a search (`PhotoSearchModel.rest`). */
    override fun closeImage() {
        guard.exclusive { imageModel = null }
    }

    /** The text encoder is loaded. */
    val textOpen: Boolean get() = guard.exclusive { textModel != null }

    /** Lets go of the text encoder only; the next search loads it again. */
    fun closeText() {
        guard.exclusive { textModel = null }
    }

    override fun close() {
        guard.exclusive {
            imageModel = null
            textModel = null
        }
    }

    companion object {
        private const val IMAGE_INPUT = "pixels"
        private const val TEXT_INPUT = "tokens"
        private const val OUTPUT = "embedding"
        private const val IMAGE_MODEL = "ClipImage"
        private const val TEXT_MODEL = "ClipText"

        private val IMAGE_SHAPE = numbers(1, 3, ClipModels.IMAGE_SIDE, ClipModels.IMAGE_SIDE)
        private val IMAGE_STRIDES = numbers(3 * ClipModels.IMAGE_SIDE * ClipModels.IMAGE_SIDE, ClipModels.IMAGE_SIDE * ClipModels.IMAGE_SIDE, ClipModels.IMAGE_SIDE, 1)
        private val TEXT_SHAPE = numbers(1, ClipTokenizer.CONTEXT)
        private val TEXT_STRIDES = numbers(ClipTokenizer.CONTEXT, 1)

        private fun numbers(vararg n: Int): List<NSNumber> = n.map { NSNumber(int = it) }

        private fun modelUrl(name: String): NSURL? = com.cairnlabs.core.smart.IosCoreMl.url(name)

        /** The encoders, each loaded from its downloaded model at first use. */
        fun open(): IosClipModels = IosClipModels()

        /**
         * The tokenizer's merges: the downloaded `clip_bpe.txt` (Android's `clip_bpe.txt.gz`, uncompressed), as the
         * downloader read it after checking its SHA-256; null while it is not here.
         */
        fun tokenizer(merges: ByteArray?): ClipTokenizer? =
            merges?.let { runCatching { ClipTokenizer(it.decodeToString().lines().drop(1)) }.getOrNull() }
    }
}
