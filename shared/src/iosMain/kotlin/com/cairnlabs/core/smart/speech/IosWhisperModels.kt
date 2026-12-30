package com.cairnlabs.core.smart.speech

import com.cairnlabs.core.crypto.UseGuard
import com.cairnlabs.core.smart.IosCoreMl
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.autoreleasepool
import kotlinx.cinterop.usePinned
import platform.CoreML.MLModel
import platform.CoreML.MLMultiArrayDataTypeFloat32
import platform.CoreML.MLMultiArrayDataTypeInt32
import platform.Foundation.NSURL

/**
 * Whisper base.en on iPhone, on Core ML (part of iOS), as Android's `AndroidWhisperModels` on ONNX Runtime: the same
 * weights converted by `tools/whisper_coreml_export.py` into `WhisperEncoder.mlpackage` and `WhisperDecoder.mlpackage`,
 * downloaded once when the owner turns speech to text on and compiled on the phone (`IosModelDownloader`, Owner
 * 2026-12-25). They keep Android's model id ([SPEECH_MODEL_ID]): iosApp/Cairn/Models/README.txt says why the
 * transcripts count as Android's.
 *
 * The encoder gives `hidden` (1 × 1500 × 512, float16), read here once per window into a Kotlin array, which the
 * decoder is given at every step and which is zeroed when the window closes. The decoder has no cache: each step feeds
 * all 224 places ([StatelessWhisperWindow]) and gives the scores at the last real one. Both models load on the first
 * window and are let go of at the lock ([close]). One run at a time; every run in its own autorelease pool.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class IosWhisperModels private constructor(
    private val encoderUrl: NSURL,
    private val decoderUrl: NSURL,
) : WhisperModels {
    private val guard = UseGuard()
    private var encoder: MLModel? = null
    private var decoder: MLModel? = null

    override fun begin(features: FloatArray): WhisperWindow = guard.exclusive {
        require(features.size == WhisperMel.N_MELS * WhisperMel.FRAMES) { "not one window of features" }
        val enc = encoder ?: IosCoreMl.load(encoderUrl).also { encoder = it }
        val dec = decoder ?: IosCoreMl.load(decoderUrl).also { decoder = it }
        val hidden = autoreleasepool {
            features.usePinned { pin ->
                val result = IosCoreMl.run(enc, mapOf(MEL to IosCoreMl.input(pin.addressOf(0), MEL_SHAPE, MLMultiArrayDataTypeFloat32)))
                IosCoreMl.read(result, HIDDEN, HIDDEN_SIZE)
            }
        } ?: throw IllegalStateException("the encoder gave no output")
        val last = IntArray(1)
        StatelessWhisperWindow(
            step = { tokens, at, into, offset -> step(dec, hidden, tokens, last, at, into, offset) },
            onClose = {
                hidden.fill(0f)
                last[0] = 0
            },
        )
    }

    /** One decoder run: the scores at place [at] of [tokens], into [into] from [offset]. */
    private fun step(dec: MLModel, hidden: FloatArray, tokens: IntArray, last: IntArray, at: Int, into: FloatArray, offset: Int) = guard.exclusive {
        last[0] = at
        val scores = autoreleasepool {
            tokens.usePinned { t ->
                hidden.usePinned { h ->
                    last.usePinned { l ->
                        val result = IosCoreMl.run(
                            dec,
                            mapOf(
                                TOKENS to IosCoreMl.input(t.addressOf(0), TOKENS_SHAPE, MLMultiArrayDataTypeInt32),
                                HIDDEN to IosCoreMl.input(h.addressOf(0), HIDDEN_SHAPE, MLMultiArrayDataTypeFloat32),
                                LAST to IosCoreMl.input(l.addressOf(0), LAST_SHAPE, MLMultiArrayDataTypeInt32),
                            ),
                        )
                        IosCoreMl.read(result, LOGITS, Whisper.VOCAB)
                    }
                }
            }
        } ?: throw IllegalStateException("the decoder gave no scores")
        try {
            scores.copyInto(into, offset)
        } finally {
            scores.fill(0f)
        }
    }

    override fun close() {
        guard.exclusive {
            encoder = null
            decoder = null
        }
    }

    companion object {
        private const val ENCODER = "WhisperEncoder"
        private const val DECODER = "WhisperDecoder"

        private const val MEL = "mel"
        private const val HIDDEN = "hidden"
        private const val TOKENS = "tokens"
        private const val LAST = "last"
        private const val LOGITS = "logits"

        private const val HIDDEN_PLACES = 1500
        private const val HIDDEN_WIDTH = 512
        private const val HIDDEN_SIZE = HIDDEN_PLACES * HIDDEN_WIDTH

        private val MEL_SHAPE = listOf(1, WhisperMel.N_MELS, WhisperMel.FRAMES)
        private val HIDDEN_SHAPE = listOf(1, HIDDEN_PLACES, HIDDEN_WIDTH)
        private val TOKENS_SHAPE = listOf(1, StatelessWhisperWindow.PLACES)
        private val LAST_SHAPE = listOf(1)

        /** The models, loaded on the first window; null while they are not downloaded (the reading waits for them). */
        fun open(): IosWhisperModels? = runCatching {
            val encoder = IosCoreMl.url(ENCODER) ?: return null
            val decoder = IosCoreMl.url(DECODER) ?: return null
            IosWhisperModels(encoder, decoder)
        }.getOrNull()

        /**
         * The token bytes: the downloaded `whisper_vocab.bin` (Android's `whisper_vocab.bin.gz`, uncompressed), as the
         * downloader read it after checking its SHA-256; null while it is not here.
         */
        fun vocab(bytes: ByteArray?): WhisperVocab? = bytes?.let { runCatching { WhisperVocab.parse(it) }.getOrNull() }
    }
}
