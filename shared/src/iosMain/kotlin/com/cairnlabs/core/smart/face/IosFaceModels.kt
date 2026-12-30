package com.cairnlabs.core.smart.face

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.smart.IosCoreMl
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.usePinned
import platform.CoreML.MLModel
import platform.CoreML.MLMultiArrayDataTypeFloat32
import platform.Foundation.NSURL

/**
 * Face grouping's two models on iPhone, on Core ML (part of iOS), as Android's `AndroidFaceModels` on ONNX Runtime: YuNet
 * 2023mar (MIT) and AuraFace v1 (Apache 2.0), converted from the same ONNX files by `tools/face_coreml_export.py` into
 `FaceDetect.mlpackage` and `FaceRecognize.mlpackage`, downloaded once when the owner turns face grouping on and
 * compiled on the phone (`IosModelDownloader`, Owner 2026-12-25). They keep Android's model id ([FACE_MODEL_ID]):
 * iosApp/Cairn/Models/README.txt says why the face vectors count as Android's. The inputs are the shared preparations ([YuNet.prepare], [FaceAlign.crop]), seen in place by Core ML and
 * zeroed by [FaceModel]; the twelve outputs are read in C order, as ONNX Runtime gives them.
 *
 * Both load on the first photo and are let go of ([close]) when reading has nothing left in a run (`FaceModel.rest`,
 * review fix 2026-12-25: AuraFace's weights are not held while idle) and at the lock. One run at a time.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class IosFaceModels private constructor(
    private val detectorUrl: NSURL,
    private val recognizerUrl: NSURL,
) : FaceModels {
    private val guard = UseGuard()
    private var detector: MLModel? = null
    private var recognizer: MLModel? = null

    override fun detect(input: FloatArray): YuNetOutputs = guard.exclusive {
        require(input.size == 3 * YuNet.SIDE * YuNet.SIDE) { "not YuNet's input" }
        val model = detector ?: IosCoreMl.load(detectorUrl).also { detector = it }
        autoreleasepool {
            input.usePinned { pin ->
                val result = IosCoreMl.run(model, mapOf(DETECT_INPUT to IosCoreMl.input(pin.addressOf(0), DETECT_SHAPE, MLMultiArrayDataTypeFloat32)))
                fun out(name: String, stride: Int, per: Int): FloatArray {
                    val cells = (YuNet.SIDE / stride) * (YuNet.SIDE / stride)
                    return IosCoreMl.read(result, "${name}_$stride", cells * per) ?: throw IllegalStateException("no $name")
                }
                YuNetOutputs(
                    YuNet.STRIDES.map { out("cls", it, 1) }, YuNet.STRIDES.map { out("obj", it, 1) },
                    YuNet.STRIDES.map { out("bbox", it, 4) }, YuNet.STRIDES.map { out("kps", it, 10) },
                )
            }
        }
    }

    override fun embed(face: FloatArray): FloatArray = guard.exclusive {
        require(face.size == 3 * FaceAlign.SIZE * FaceAlign.SIZE) { "not a 112 square" }
        val model = recognizer ?: IosCoreMl.load(recognizerUrl).also { recognizer = it }
        autoreleasepool {
            face.usePinned { pin ->
                val result = IosCoreMl.run(model, mapOf(EMBED_INPUT to IosCoreMl.input(pin.addressOf(0), EMBED_SHAPE, MLMultiArrayDataTypeFloat32)))
                IosCoreMl.read(result, EMBED_OUTPUT, FaceData.DIM)
            }
        } ?: throw IllegalStateException("no embedding")
    }

    override fun close() {
        guard.exclusive {
            detector = null
            recognizer = null
        }
    }

    companion object {
        private const val DETECTOR = "FaceDetect"
        private const val RECOGNIZER = "FaceRecognize"
        private const val DETECT_INPUT = "input"
        private const val EMBED_INPUT = "data"
        private const val EMBED_OUTPUT = "embedding"

        private val DETECT_SHAPE = listOf(1, 3, YuNet.SIDE, YuNet.SIDE)
        private val EMBED_SHAPE = listOf(1, 3, FaceAlign.SIZE, FaceAlign.SIZE)

        /** The models, loaded on the first photo; null while they are not downloaded (the reading waits for them). */
        fun open(): IosFaceModels? = runCatching {
            val detector = IosCoreMl.url(DETECTOR) ?: return null
            val recognizer = IosCoreMl.url(RECOGNIZER) ?: return null
            IosFaceModels(detector, recognizer)
        }.getOrNull()
    }
}
