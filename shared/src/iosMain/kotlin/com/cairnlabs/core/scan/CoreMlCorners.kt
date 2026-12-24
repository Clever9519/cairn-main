package com.cairnlabs.core.scan

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.usePinned
import platform.CoreML.MLComputeUnits
import platform.CoreML.MLComputeUnitsAll
import platform.CoreML.MLComputeUnitsCPUOnly
import platform.CoreML.MLDictionaryFeatureProvider
import platform.CoreML.MLFeatureProviderProtocol
import platform.CoreML.MLFeatureValue
import platform.CoreML.MLModel
import platform.CoreML.MLModelConfiguration
import platform.CoreML.MLMultiArray
import platform.CoreML.MLMultiArrayDataTypeFloat32
import platform.CoreML.create
import platform.CoreML.objectAtIndexedSubscript
import platform.Foundation.NSBundle
import platform.Foundation.NSLock

/**
 * P33.23 (Owner, build 19: "he wants the best"): Android's page-corner network on iPhone, through Core ML, which is part
 * of iOS: no library, no download, nothing leaves the phone (rule 3). `Corners.mlmodel` holds the weights of Android's
 * `corners.onnx` (MIT), rewritten by `tools/make_corners_mlmodel.py`; Xcode compiles it into the app.
 *
 * - **Trusted only after a test:** [open] shows it a drawn page and a blank wall ([CornerSelfTest]), first on whatever
 *   chip Core ML picks, then on the processor alone. If neither is right, null, and [VisionCorners] is used.
 * - **"No page" is the answer** ([noPageIsFinal]): nothing else looks for one on a wall.
 * - **Plaintext:** the input is a camera frame's or a photo's colours in the caller's own array, which Core ML reads
 *   where it lies and the caller zeroes ([CornerModel]). Core ML's working copies are its own memory, freed and not
 *   zeroed by us: the same platform limit as ONNX Runtime's on Android (SECURITY_REVIEW, P34).
 * - One look at a time: a frame and a photo may ask at once, from two queues.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class CoreMlCorners private constructor(model: MLModel) : CornerNet {
    private val lock = NSLock()
    private var model: MLModel? = model

    override val noPageIsFinal: Boolean get() = true

    override fun run(input: FloatArray): FloatArray? {
        if (input.size != SIDE * SIDE * 3) return null
        lock.lock()
        try {
            val m = model ?: return null
            return autoreleasepool { input.usePinned { pinned -> look(m, pinned.addressOf(0)) } }
        } catch (_: Throwable) {
            return null
        } finally {
            lock.unlock()
        }
    }

    private fun look(m: MLModel, colours: kotlinx.cinterop.CPointer<kotlinx.cinterop.FloatVar>): FloatArray? {
        val array = MLMultiArray.create(
            dataPointer = colours,
            shape = listOf(1, SIDE, SIDE, 3),
            dataType = MLMultiArrayDataTypeFloat32,
            strides = listOf(SIDE * SIDE * 3, SIDE * 3, 3, 1),
            deallocator = null,
            error = null,
        ) ?: return null
        val asked = MLDictionaryFeatureProvider(mapOf<Any?, Any?>("input" to MLFeatureValue.featureValueWithMultiArray(array)), null)
        val answer: MLFeatureProviderProtocol = m.predictionFromFeatures(asked, null) ?: return null
        val coords = answer.featureValueForName("coords")?.multiArrayValue ?: return null
        val score = answer.featureValueForName("score_logit")?.multiArrayValue ?: return null
        if (coords.count.toInt() < 8 || score.count.toInt() < 1) return null
        return FloatArray(9) { i -> if (i < 8) number(coords, i) else number(score, 0) }
    }

    private fun number(array: MLMultiArray, at: Int): Float = array.objectAtIndexedSubscript(at.toLong()).floatValue

    override fun close() {
        lock.lock()
        model = null
        lock.unlock()
    }

    companion object {
        private const val SIDE = CornerModel.SIDE

        /** The model from the app's own files, tested; null if it is missing or answers wrongly. Scanner's queue. */
        fun open(): CoreMlCorners? {
            for (units in listOf(MLComputeUnitsAll, MLComputeUnitsCPUOnly)) {
                val net = load(units) ?: continue
                if (CornerSelfTest.passes(net)) return net
                net.close()
            }
            return null
        }

        private fun load(units: MLComputeUnits): CoreMlCorners? = runCatching {
            val url = NSBundle.mainBundle.URLForResource("Corners", withExtension = "mlmodelc") ?: return null
            val how = MLModelConfiguration().apply { computeUnits = units }
            MLModel.modelWithContentsOfURL(url, configuration = how, error = null)?.let(::CoreMlCorners)
        }.getOrNull()
    }
}
