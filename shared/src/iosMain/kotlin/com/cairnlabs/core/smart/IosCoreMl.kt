package com.cairnlabs.core.smart

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.ShortVar
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import platform.CoreML.MLComputeUnitsAll
import platform.CoreML.MLDictionaryFeatureProvider
import platform.CoreML.MLFeatureProviderProtocol
import platform.CoreML.MLFeatureValue
import platform.CoreML.MLModel
import platform.CoreML.MLModelConfiguration
import platform.CoreML.MLMultiArray
import platform.CoreML.MLMultiArrayDataType
import platform.CoreML.MLMultiArrayDataTypeFloat16
import platform.CoreML.MLMultiArrayDataTypeFloat32
import platform.CoreML.MLMultiArrayDataTypeInt32
import platform.CoreML.create
import platform.CoreML.objectAtIndexedSubscript
import platform.CoreML.setObject
import platform.CoreVideo.CVPixelBufferGetBaseAddress
import platform.CoreVideo.CVPixelBufferGetBytesPerRow
import platform.CoreVideo.CVPixelBufferGetHeight
import platform.CoreVideo.CVPixelBufferGetPixelFormatType
import platform.CoreVideo.CVPixelBufferGetWidth
import platform.CoreVideo.CVPixelBufferIsPlanar
import platform.CoreVideo.CVPixelBufferLockBaseAddress
import platform.CoreVideo.CVPixelBufferRef
import platform.CoreVideo.CVPixelBufferUnlockBaseAddress
import platform.CoreVideo.kCVPixelFormatType_OneComponent16Half
import platform.CoreVideo.kCVReturnSuccess
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.posix.memset

/**
 * Core ML for speech to text and faces on iPhone (2026-12-25), in the forms `CoreMlCorners` has compiled since build 19:
 * models downloaded once when the owner turns their feature on, checked and compiled on the phone (`IosModelDownloader`,
 * Owner 2026-12-25), `MLComputeUnitsAll` (the Neural Engine where it can), inputs seen in place over the caller's
 * pinned Kotlin arrays, which the caller zeroes.
 *
 * Outputs are read whatever their element type and layout ([read]): float16 and float32 straight from the array's
 * memory, or its pixel buffer's, by their strides ([CoreMlLayout]), anything else through NSNumber by its C-ordered index.
 * The output's memory is zeroed whether or not it was read; Core ML's working copies inside it cannot be reached (as ONNX Runtime's on
 * Android, SECURITY_REVIEW P34).
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal object IosCoreMl {
    /** The compiled model of the downloaded package [name] ("FaceDetect"), or null while it is not downloaded. */
    fun url(name: String): NSURL? = IosModelFolder.compiled(name)

    /**
     * The compiled model at [url]; throws [ModelNotLoaded] when Core ML cannot load it, as a session that cannot start on
     * Android does: the file, not what was being read, is at fault, so the loop leaves this model until the next unlock.
     */
    fun load(url: NSURL): MLModel = autoreleasepool {
        val how = MLModelConfiguration().apply { computeUnits = MLComputeUnitsAll }
        MLModel.modelWithContentsOfURL(url, configuration = how, error = null)
    } ?: throw ModelNotLoaded()

    /** C-ordered strides of [shape]. */
    private fun strides(shape: List<Int>): List<Int> {
        val out = IntArray(shape.size)
        var n = 1
        for (d in shape.indices.reversed()) {
            out[d] = n
            n *= shape[d]
        }
        return out.toList()
    }

    /**
     * An input over [data] (the caller's array, pinned by the caller until the run is over), of [shape] in C order.
     * No deallocator: the memory is the caller's, never Core ML's to free.
     */
    fun input(data: COpaquePointer, shape: List<Int>, type: MLMultiArrayDataType): MLFeatureValue {
        val array = MLMultiArray.create(
            dataPointer = data,
            shape = shape,
            dataType = type,
            strides = strides(shape),
            deallocator = null,
            error = null,
        ) ?: throw IllegalStateException("Core ML refused the input")
        return MLFeatureValue.featureValueWithMultiArray(array)
    }

    /** One run of [model] over [inputs]; throws when Core ML refuses. Call inside an autorelease pool. */
    fun run(model: MLModel, inputs: Map<String, MLFeatureValue>): MLFeatureProviderProtocol {
        val asked = MLDictionaryFeatureProvider(HashMap<Any?, Any?>().apply { putAll(inputs) }, null)
        return model.predictionFromFeatures(asked, null) ?: throw IllegalStateException("Core ML could not run")
    }

    private class Read(val numbers: FloatArray?)

    /**
     * An output the Neural Engine left in a pixel buffer of float16 numbers (millions of them for text reading, so never one
     * NSNumber at a time): locked, read by its rows, zeroed whole, and unlocked. Null when it is not one of those or could
     * not be locked; its numbers are null when they are not [count].
     */
    private fun readPixels(pixels: CVPixelBufferRef, type: MLMultiArrayDataType, shape: IntArray, count: Int): Read? {
        if (type != MLMultiArrayDataTypeFloat16 || CVPixelBufferIsPlanar(pixels)) return null
        if (CVPixelBufferGetPixelFormatType(pixels) != kCVPixelFormatType_OneComponent16Half) return null
        // Not "read only": it is zeroed.
        if (CVPixelBufferLockBaseAddress(pixels, 0u) != kCVReturnSuccess) return null
        try {
            val base = CVPixelBufferGetBaseAddress(pixels) ?: return null
            val rowBytes = CVPixelBufferGetBytesPerRow(pixels).toLong()
            val height = CVPixelBufferGetHeight(pixels).toLong()
            val strides = CoreMlLayout.pixelStrides(shape, CVPixelBufferGetWidth(pixels).toInt(), height.toInt(), (rowBytes / 2).toInt()) ?: return null
            try {
                if (CoreMlLayout.count(shape) != count.toLong()) return Read(null)
                val p = base.reinterpret<ShortVar>()
                return Read(FloatArray(count).also { out -> CoreMlLayout.cOrder(shape, strides, out) { CoreMlLayout.halfToFloat(p[it].toInt()) } })
            } finally {
                memset(base, 0, (rowBytes * height).convert())
            }
        } finally {
            CVPixelBufferUnlockBaseAddress(pixels, 0u)
        }
    }

    /**
     * Output [name] of [result], [count] numbers in C order, or null when it is missing or of another size. Its memory
     * is zeroed on every way out. Call inside the same autorelease pool as [run].
     */
    fun read(result: MLFeatureProviderProtocol, name: String, count: Int): FloatArray? {
        val array = result.featureValueForName(name)?.multiArrayValue ?: return null
        val shape = array.shape.map { (it as NSNumber).intValue }.toIntArray()
        val strides = array.strides.map { (it as NSNumber).intValue }.toIntArray()
        val type = array.dataType
        val pixels = array.pixelBuffer
        // Read by its rows, and zeroed there already.
        var zeroed = false
        // An array over any other pixel buffer is read only through NSNumber, which locks it as Apple asks.
        @Suppress("DEPRECATION")
        val base: COpaquePointer? = if (array.pixelBuffer == null && shape.size == strides.size) array.dataPointer else null
        try {
            pixels?.let { readPixels(it, type, shape, count) }?.let { read ->
                zeroed = true
                return read.numbers
            }
            if (array.count != count.toLong()) return null
            val out = FloatArray(count)
            when {
                base != null && type == MLMultiArrayDataTypeFloat16 -> {
                    val p = base.reinterpret<ShortVar>()
                    CoreMlLayout.cOrder(shape, strides, out) { CoreMlLayout.halfToFloat(p[it].toInt()) }
                }
                base != null && type == MLMultiArrayDataTypeFloat32 -> {
                    val p = base.reinterpret<FloatVar>()
                    CoreMlLayout.cOrder(shape, strides, out) { p[it] }
                }
                else -> for (i in 0 until count) out[i] = array.objectAtIndexedSubscript(i.toLong()).floatValue
            }
            return out
        } finally {
            when {
                zeroed -> {}
                base != null && type == MLMultiArrayDataTypeFloat16 ->
                    memset(base, 0, (CoreMlLayout.span(shape, strides) * 2).convert())
                base != null && (type == MLMultiArrayDataTypeFloat32 || type == MLMultiArrayDataTypeInt32) ->
                    memset(base, 0, (CoreMlLayout.span(shape, strides) * 4).convert())
                else -> {
                    val zero = NSNumber(float = 0f)
                    for (i in 0L until array.count) array.setObject(zero, atIndexedSubscript = i)
                }
            }
        }
    }
}
