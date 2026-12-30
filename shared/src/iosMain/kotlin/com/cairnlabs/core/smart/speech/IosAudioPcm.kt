package com.cairnlabs.core.smart.speech

import com.cairnlabs.core.engine.VaultLockedException
import com.cairnlabs.core.media.DecryptingReader
import com.cairnlabs.core.smart.IosSoundKind
import com.cairnlabs.core.smart.SmartFile
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.AudioToolbox.AudioFileClose
import platform.AudioToolbox.AudioFileID
import platform.AudioToolbox.AudioFileIDVar
import platform.AudioToolbox.AudioFileOpenWithCallbacks
import platform.AudioToolbox.ExtAudioFileDispose
import platform.AudioToolbox.ExtAudioFileGetProperty
import platform.AudioToolbox.ExtAudioFileRead
import platform.AudioToolbox.ExtAudioFileRef
import platform.AudioToolbox.ExtAudioFileRefVar
import platform.AudioToolbox.ExtAudioFileSetProperty
import platform.AudioToolbox.ExtAudioFileWrapAudioFileID
import platform.AudioToolbox.kExtAudioFileProperty_ClientDataFormat
import platform.AudioToolbox.kExtAudioFileProperty_FileDataFormat
import platform.CoreAudioTypes.AudioBufferList
import platform.CoreAudioTypes.AudioStreamBasicDescription
import platform.CoreAudioTypes.kAudioFormatFlagIsFloat
import platform.CoreAudioTypes.kAudioFormatFlagIsPacked
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.posix.memcpy
import platform.posix.memset
import kotlin.math.roundToInt

/**
 * A recording's sound for speech to text on iPhone, as Android's `AndroidAudioPcm`: decoded in memory as it is read and
 * turned into 16 kHz mono by the shared [Resampler]; **never a file** (iPhone rule 6). Apple's AudioFile reads the item
 * through two callbacks over a [DecryptingReader], one 64 KiB chunk decrypted at a time, so a long recording is never
 * whole in memory, and ExtAudioFile decodes it to float samples at the file's own rate. The app's own recordings are AAC
 * in ADTS frames (`IosAudioCapture`, as Android's): AudioFile is told so; other sounds by the type they were added with
 * ([IosSoundKind]), or found by AudioFile itself.
 *
 * Every buffer of ours is zero-filled after use; the decoder's own working memory is Apple's and cannot be reached (as
 * MediaCodec's on Android). A lock closes the item under the reader: the next read fails and the look ends. Worker
 * thread; the callbacks run on it, inside [ExtAudioFileRead].
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosAudioPcm private constructor(
    private val source: Source,
    private val ref: StableRef<Source>,
    private val fileId: AudioFileID,
    private val ext: ExtAudioFileRef,
    private val channels: Int,
    rate: Int,
) : PcmSource {
    /** The item's plaintext for AudioFile's callbacks. */
    internal class Source(private val reader: DecryptingReader) {
        val size: Long get() = reader.size
        private val scratch = ByteArray(SCRATCH_BYTES)

        /** A read failed (the vault locked, or the item could not be read): the decode ends. */
        var failed = false
            private set

        /** The lock that ended a read, kept so [step] rethrows it and the look is not saved as finished. */
        var locked: VaultLockedException? = null
            private set

        /** AudioFile's read: up to [count] bytes from [position] into [buffer]. Never throws (a C callback). */
        fun readInto(position: Long, count: Int, buffer: COpaquePointer?, actual: CPointer<UIntVar>?): Int {
            actual?.pointed?.value = 0u
            if (buffer == null || position < 0 || count < 0) return READ_FAILED
            return try {
                val want = minOf(count.toLong(), (reader.size - position).coerceAtLeast(0L)).toInt()
                val out = buffer.reinterpret<ByteVar>()
                var got = 0
                while (got < want) {
                    val n = reader.readAt(position + got, scratch, 0, minOf(scratch.size, want - got))
                    if (n <= 0) break
                    scratch.usePinned { memcpy(out + got, it.addressOf(0), n.convert()) }
                    scratch.fill(0, 0, n)
                    got += n
                }
                actual?.pointed?.value = got.toUInt()
                0
            } catch (e: Throwable) {
                failed = true
                if (e is VaultLockedException) locked = e
                scratch.fill(0)
                READ_FAILED
            }
        }

        fun close() {
            scratch.fill(0)
            runCatching { reader.close() }
        }
    }

    private val resampler = Resampler(rate)
    private val raw = FloatArray(CHUNK_FRAMES * channels)
    private val mono = FloatArray(CHUNK_FRAMES)
    private var done = false
    private var closed = false

    override fun read(into: FloatArray, offset: Int, length: Int): Int {
        while (true) {
            val n = resampler.take(into, offset, length)
            if (n > 0 || done) return n
            step()
        }
    }

    /** The next chunk from the decoder, as mono into the resampler; at the end, the resampler is told so. */
    private fun step() {
        check(!closed) { "closed" }
        val frames = memScoped {
            val count = alloc<UIntVar>()
            count.value = CHUNK_FRAMES.toUInt()
            val list = alloc<AudioBufferList>()
            list.mNumberBuffers = 1u
            val buffer = list.mBuffers[0]
            buffer.mNumberChannels = channels.toUInt()
            buffer.mDataByteSize = (raw.size * 4).toUInt()
            val status = raw.usePinned { pin ->
                buffer.mData = pin.addressOf(0)
                ExtAudioFileRead(ext, count.ptr, list.ptr)
            }
            buffer.mData = null
            source.locked?.let { throw it }
            check(status == 0 && !source.failed) { "the sound could not be decoded further" }
            count.value.toInt().coerceIn(0, CHUNK_FRAMES)
        }
        if (frames == 0) {
            resampler.finish()
            done = true
            return
        }
        for (f in 0 until frames) {
            var s = 0f
            for (c in 0 until channels) s += raw[f * channels + c]
            mono[f] = s / channels
        }
        resampler.push(mono, 0, frames)
        raw.fill(0f, 0, frames * channels)
        mono.fill(0f, 0, frames)
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { ExtAudioFileDispose(ext) }
        runCatching { AudioFileClose(fileId) }
        runCatching { ref.dispose() }
        source.close()
        resampler.wipe()
        raw.fill(0f)
        mono.fill(0f)
    }

    companion object {
        /** Frames asked of the decoder at a time: about a tenth of a second at 48 kHz. */
        private const val CHUNK_FRAMES = 4096

        /** More channels than this are mixed down by the decoder to two. */
        private const val MAX_CHANNELS = 8

        /**
         * [file]'s sound, ready to read; null when the phone cannot decode it. A lock closes the file under it. The
         * reader's own length is used, never the item's: a smaller Drive copy is a file of its own size (§26.10). Worker
         * thread.
         */
        fun open(file: SmartFile): PcmSource? {
            val reader = DecryptingReader(file.open())
            try {
                val first = ByteArray(com.cairnlabs.core.audio.Adts.HEADER_BYTES)
                val got = if (reader.size >= first.size) reader.readAt(0, first, 0, first.size) else 0
                val hint = IosSoundKind.hint(first, maxOf(0, got), file.mimeType)
                first.fill(0)
                return made(reader, hint) ?: run { reader.close(); null }
            } catch (e: Exception) {
                runCatching { reader.close() }
                if (e is com.cairnlabs.core.engine.VaultLockedException) throw e
                return null
            }
        }

        /** AudioFile over [reader] and ExtAudioFile decoding it to float at its own rate; null when either refuses. */
        private fun made(reader: DecryptingReader, hint: Int): IosAudioPcm? {
            val source = Source(reader)
            val ref = StableRef.create(source)
            var fileId: AudioFileID? = null
            var ext: ExtAudioFileRef? = null
            var out: IosAudioPcm? = null
            try {
                memScoped {
                    val id = alloc<AudioFileIDVar>()
                    val opened = AudioFileOpenWithCallbacks(
                        ref.asCPointer(),
                        staticCFunction { client, position, count, buffer, actual ->
                            client?.asStableRef<Source>()?.get()?.readInto(position, count.toInt(), buffer, actual) ?: READ_FAILED
                        },
                        null,
                        staticCFunction { client -> client?.asStableRef<Source>()?.get()?.size ?: 0L },
                        null,
                        hint.toUInt(),
                        id.ptr,
                    )
                    if (opened != 0) return null
                    fileId = id.value ?: return null
                    val wrapped = alloc<ExtAudioFileRefVar>()
                    if (ExtAudioFileWrapAudioFileID(fileId, false, wrapped.ptr) != 0) return null
                    ext = wrapped.value ?: return null

                    val format = alloc<AudioStreamBasicDescription>()
                    memset(format.ptr, 0, sizeOf<AudioStreamBasicDescription>().convert())
                    val size = alloc<UIntVar>()
                    size.value = sizeOf<AudioStreamBasicDescription>().convert()
                    if (ExtAudioFileGetProperty(ext, kExtAudioFileProperty_FileDataFormat, size.ptr, format.ptr) != 0) return null
                    val rate = format.mSampleRate.roundToInt()
                    val fileChannels = format.mChannelsPerFrame.toInt()
                    if (rate !in 1000..768_000 || fileChannels <= 0) return null
                    val channels = if (fileChannels > MAX_CHANNELS) 2 else fileChannels

                    // Float samples, interleaved, at the file's own rate: the shared resampler makes the 16 kHz.
                    val client = alloc<AudioStreamBasicDescription>()
                    memset(client.ptr, 0, sizeOf<AudioStreamBasicDescription>().convert())
                    client.mSampleRate = format.mSampleRate
                    client.mFormatID = kAudioFormatLinearPCM
                    client.mFormatFlags = kAudioFormatFlagIsFloat or kAudioFormatFlagIsPacked
                    client.mBytesPerPacket = (4 * channels).toUInt()
                    client.mFramesPerPacket = 1u
                    client.mBytesPerFrame = (4 * channels).toUInt()
                    client.mChannelsPerFrame = channels.toUInt()
                    client.mBitsPerChannel = 32u
                    if (ExtAudioFileSetProperty(ext, kExtAudioFileProperty_ClientDataFormat, sizeOf<AudioStreamBasicDescription>().convert(), client.ptr) != 0) {
                        return null
                    }
                    out = IosAudioPcm(source, ref, fileId!!, ext!!, channels, rate)
                }
                return out
            } finally {
                // Anything not handed to a source is let go of here; the reader is the caller's until then.
                if (out == null) {
                    ext?.let { runCatching { ExtAudioFileDispose(it) } }
                    fileId?.let { runCatching { AudioFileClose(it) } }
                    runCatching { ref.dispose() }
                }
            }
        }
    }
}

/** A failed read, for AudioFile: `kAudioFileUnspecifiedError` ('wht?'). */
private const val READ_FAILED = 0x7768743F

/** The most bytes AudioFile is given from one copy. */
private const val SCRATCH_BYTES = 64 * 1024
