package com.cairnlabs.core.smart.text

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.smart.IosCoreMl
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.usePinned
import platform.CoreML.MLModel
import platform.CoreML.MLModelCreatorDefinedKey
import platform.CoreML.MLMultiArrayDataTypeFloat32
import platform.Foundation.NSURL

/**
 * Text reading's two networks on iPhone, on Core ML (part of iOS), as Android's `AndroidOcrModels` on ONNX Runtime: PP-OCRv6
 * small (Apache 2.0), the very weights of Android's two files, turned into `TextFind.mlpackage` and `TextRead.mlpackage` by
 * `tools/text_coreml_export.py`. They keep Android's model id ([TEXT_MODEL_ID]), so what either phone read is not read again.
 *
 * Not switched on (Owner 2026-12-29: off until the files are on the model host and checked): iPhone's model list has no
 * text files, so [open] finds nothing and gives null.
 *
 * Everything around the networks is shared: the pictures come from [PageReader], put into the sizes Core ML takes and cut
 * back by [RoomOcrModels], which zeroes its copies. Here the inputs are seen in place and the outputs zeroed once read
 * ([IosCoreMl.read]); Core ML's own working memory cannot be reached, as ONNX Runtime's on Android. Both load on first use
 * and are let go of by [close], when reading has nothing left (`TextModel.rest`) and at the lock. One run at a time.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class IosTextNetworks(private val finderUrl: NSURL, reader: MLModel, private val classes: Int) : TextNetworks {
    private val guard = UseGuard()
    private var finderModel: MLModel? = null
    private var readerModel: MLModel? = reader

    override fun find(room: FloatArray, height: Int, width: Int): FloatArray = guard.exclusive {
        require(room.size == 3 * height * width) { "not the finder's input" }
        val model = finderModel ?: IosCoreMl.load(finderUrl).also { finderModel = it }
        autoreleasepool {
            room.usePinned { pin ->
                val result = IosCoreMl.run(model, mapOf(INPUT to IosCoreMl.input(pin.addressOf(0), listOf(1, 3, height, width), MLMultiArrayDataTypeFloat32)))
                IosCoreMl.read(result, FOUND, height * width)
            }
        } ?: throw IllegalStateException("no text map")
    }

    override fun read(room: FloatArray, width: Int, steps: Int, index: IntArray, prob: FloatArray) {
        guard.exclusive {
            require(room.size == 3 * PageReader.REC_HEIGHT * width) { "not the reader's input" }
            val model = readerModel ?: throw IllegalStateException("closed")
            val all = TextRooms.steps(width)
            require(steps <= all && steps <= index.size && steps <= prob.size) { "more places than the reader has" }
            val scores = autoreleasepool {
                room.usePinned { pin ->
                    val shape = listOf(1, 3, PageReader.REC_HEIGHT, width)
                    val result = IosCoreMl.run(model, mapOf(INPUT to IosCoreMl.input(pin.addressOf(0), shape, MLMultiArrayDataTypeFloat32)))
                    IosCoreMl.read(result, SCORES, all * classes)
                }
            } ?: throw IllegalStateException("no scores")
            try {
                TextRooms.best(scores, classes, steps, index, prob)
            } finally {
                scores.fill(0f)
            }
        }
    }

    override fun close() {
        guard.exclusive {
            finderModel = null
            readerModel = null
        }
    }

    companion object {
        const val FINDER = "TextFind"
        const val READER = "TextRead"

        /** Inside the reader's package, as inside Android's file: what it can write, one to a line. */
        const val CHARACTERS = "character"
        private const val INPUT = "x"
        private const val FOUND = "found"
        private const val SCORES = "scores"

        /** The two compiled models, or null while they are not downloaded or when they are not what the app expects. */
        fun open(finder: NSURL?, reader: NSURL?): OcrModels? = runCatching {
            if (finder == null || reader == null) return null
            val model = IosCoreMl.load(reader)
            val own = model.modelDescription.metadata[MLModelCreatorDefinedKey] as? Map<*, *>
            val characters = (own?.get(CHARACTERS) as? String)?.split('\n')?.filter { it.isNotEmpty() }
            if (characters.isNullOrEmpty()) return null
            // One class for each character, and the blank and a space.
            RoomOcrModels(IosTextNetworks(finder, model, characters.size + 2), characters)
        }.getOrNull()

        fun open(): OcrModels? = open(IosCoreMl.url(FINDER), IosCoreMl.url(READER))
    }
}
