package com.cairnlabs.core.audio

import com.cairnlabs.core.camera.IosCameraPermission
import com.cairnlabs.core.crypto.VaultCrypto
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
import kotlinx.cinterop.pointed
import kotlinx.cinterop.plus
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryRecord
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation
import platform.AVFAudio.setActive
import platform.AudioToolbox.AudioQueueAllocateBuffer
import platform.AudioToolbox.AudioQueueBuffer
import platform.AudioToolbox.AudioQueueBufferRefVar
import platform.AudioToolbox.AudioQueueDispose
import platform.AudioToolbox.AudioQueueEnqueueBuffer
import platform.AudioToolbox.AudioQueueGetProperty
import platform.AudioToolbox.AudioQueueLevelMeterState
import platform.AudioToolbox.AudioQueueNewInput
import platform.AudioToolbox.AudioQueuePause
import platform.AudioToolbox.AudioQueueRef
import platform.AudioToolbox.AudioQueueRefVar
import platform.AudioToolbox.AudioQueueSetProperty
import platform.AudioToolbox.AudioQueueStart
import platform.AudioToolbox.AudioQueueStop
import platform.AudioToolbox.kAudioQueueProperty_CurrentLevelMeterDB
import platform.AudioToolbox.kAudioQueueProperty_EnableLevelMetering
import platform.CoreAudioTypes.AudioStreamBasicDescription
import platform.CoreAudioTypes.AudioStreamPacketDescription
import platform.CoreAudioTypes.kAudioFormatMPEG4AAC
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_time
import platform.posix.memcpy
import platform.posix.memset
import kotlin.concurrent.AtomicInt
import kotlin.concurrent.Volatile

/**
 * P33.12: [AudioCapture] on iPhone, as `AndroidAudioCapture`: Apple's audio queue takes the microphone and encodes AAC-LC,
 * mono, 48 kHz, and each packet is handed out with its ADTS header. **No file**: the packets go to
 * [AudioCaptureEvents.onAudio], which encrypts them, and nowhere else; the buffers are zeroed after each use.
 *
 * Packets come on the queue's own thread; starting to pause, the loudness and the end run on [work], one at a time, and
 * the end comes only after Apple says no packet is left. A phone call, or anything else that takes the microphone, ends
 * the recording and keeps what there is.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosAudioCapture : AudioCapture {
    private val work = dispatch_queue_create("cairn.audio", null)
    private var queue: AudioQueueRef? = null
    private var self: StableRef<IosAudioCapture>? = null
    private var events: AudioCaptureEvents? = null
    private var interruption: NSObjectProtocol? = null

    /** 0 not started, 1 recording, 2 ending or over. */
    private val state = AtomicInt(0)
    private val packets = AtomicInt(0)

    @Volatile
    private var failed = false
    private var paused = false

    /** It ends though nobody ended it. On [work]. */
    private var early = false
    private val frame = ByteArray(MAX_FRAME_BYTES)

    private val durationMs: Long get() = packets.value.toLong() * SAMPLES_PER_PACKET * 1000 / Adts.SAMPLE_RATE

    override fun start(events: AudioCaptureEvents): Boolean {
        if (state.value != 0 || !IosCameraPermission.microphoneAllowed()) return false
        val session = AVAudioSession.sharedInstance()
        if (!session.setCategory(AVAudioSessionCategoryRecord, error = null) || !session.setActive(true, error = null)) return false
        this.events = events
        val me = StableRef.create(this)
        self = me
        val made = makeQueue(me.asCPointer())
        queue = made
        // Set before the start: the first packets may come before it returns.
        state.value = 1
        if (made == null || !prime(made) || AudioQueueStart(made, null) != 0) {
            state.value = 2
            made?.let { AudioQueueDispose(it, true) }
            queue = null
            letGo()
            return false
        }
        interruption = NSNotificationCenter.defaultCenter.addObserverForName(AVAudioSessionInterruptionNotification, `object` = null, queue = null) { note ->
            val type = (note?.userInfo?.get(AVAudioSessionInterruptionTypeKey) as? NSNumber)?.unsignedIntegerValue
            if (type == AVAudioSessionInterruptionTypeBegan) dispatch_async(work) { endEarly() }
        }
        meter()
        return true
    }

    private fun makeQueue(user: COpaquePointer): AudioQueueRef? = memScoped {
        val format = alloc<AudioStreamBasicDescription>()
        memset(format.ptr, 0, sizeOf<AudioStreamBasicDescription>().convert())
        format.mSampleRate = Adts.SAMPLE_RATE.toDouble()
        format.mFormatID = kAudioFormatMPEG4AAC
        format.mChannelsPerFrame = Adts.CHANNELS.toUInt()
        format.mFramesPerPacket = SAMPLES_PER_PACKET.toUInt()
        val out = alloc<AudioQueueRefVar>()
        val status = AudioQueueNewInput(
            format.ptr,
            staticCFunction { userData, _, buffer, _, count, descriptions ->
                userData?.asStableRef<IosAudioCapture>()?.get()?.took(buffer, count.toInt(), descriptions)
            },
            user, null, null, 0u, out.ptr,
        )
        if (status == 0) out.value else null
    }

    private fun prime(queue: AudioQueueRef): Boolean = memScoped {
        repeat(BUFFERS) {
            val buffer = alloc<AudioQueueBufferRefVar>()
            if (AudioQueueAllocateBuffer(queue, BUFFER_BYTES.toUInt(), buffer.ptr) != 0) return false
            if (AudioQueueEnqueueBuffer(queue, buffer.value, 0u, null) != 0) return false
        }
        val on = alloc<UIntVar>()
        on.value = 1u
        AudioQueueSetProperty(queue, kAudioQueueProperty_EnableLevelMetering, on.ptr, sizeOf<UIntVar>().convert())
        true
    }

    /** The next packets. The queue's own thread; nothing may be thrown out of here. */
    private fun took(ref: CPointer<AudioQueueBuffer>?, count: Int, descriptions: CPointer<AudioStreamPacketDescription>?) {
        val buffer = ref?.pointed ?: return
        val sound = buffer.mAudioData?.reinterpret<kotlinx.cinterop.ByteVar>()
        try {
            if (!failed && sound != null && descriptions != null) {
                for (i in 0 until count) {
                    val packet = descriptions[i]
                    val size = packet.mDataByteSize.toInt()
                    if (size <= 0) continue
                    check(size <= frame.size - Adts.HEADER_BYTES) { "a packet larger than ADTS allows" }
                    frame.usePinned { memcpy(it.addressOf(Adts.HEADER_BYTES), sound + packet.mStartOffset, size.convert()) }
                    Adts.header(size, frame)
                    events?.onAudio(frame, 0, size + Adts.HEADER_BYTES)
                    packets.incrementAndGet()
                }
            }
        } catch (_: Throwable) {
            // A lock (the vault draft refuses the next packet) or a full phone: the recording ends as failed.
            failed = true
            stop()
        }
        if (sound != null) memset(sound, 0, buffer.mAudioDataBytesCapacity.convert())
        if (state.value == 1 && !failed) queue?.let { AudioQueueEnqueueBuffer(it, ref, 0u, null) }
    }

    /** The loudness, about twenty times a second, on [work]. */
    private fun meter() {
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, LEVEL_MS * NSEC_PER_MSEC.toLong()), work) {
            val q = queue
            if (state.value == 1 && q != null) {
                if (!paused) events?.onLevel(level(q), durationMs)
                meter()
            }
        }
    }

    private fun level(queue: AudioQueueRef): Float = memScoped {
        val meter = alloc<AudioQueueLevelMeterState>()
        val size = alloc<UIntVar>()
        size.value = sizeOf<AudioQueueLevelMeterState>().convert()
        if (AudioQueueGetProperty(queue, kAudioQueueProperty_CurrentLevelMeterDB, meter.ptr, size.ptr) != 0) return 0f
        ((meter.mAveragePower + 60f) / 60f).coerceIn(0f, 1f)
    }

    /** The microphone is let go while paused, so the iPhone's orange dot goes out. */
    override fun pause() = dispatch_async(work) {
        val q = queue
        if (state.value == 1 && !paused && q != null) {
            paused = true
            AudioQueuePause(q)
            AVAudioSession.sharedInstance().setActive(false, AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, null)
        }
    }

    override fun resume() = dispatch_async(work) {
        val q = queue
        if (state.value == 1 && paused && q != null) {
            paused = false
            val back = AVAudioSession.sharedInstance().setActive(true, error = null) && AudioQueueStart(q, null) == 0
            // Another app has the microphone: what was recorded is kept.
            if (!back) endEarly()
        }
    }

    override fun stop() = dispatch_async(work) { end() }

    /** A call, or another app has the microphone: what was recorded is kept, and the recorder says that it stopped early. On [work]. */
    private fun endEarly() {
        if (state.value == 1) early = true
        end()
    }

    /** On [work], once. */
    private fun end() {
        if (!state.compareAndSet(1, 2)) return
        interruption?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        interruption = null
        queue?.let {
            // "Immediate": no packet comes after this returns (at most the last eighth of a second is lost).
            AudioQueueStop(it, true)
            AudioQueueDispose(it, true)
        }
        queue = null
        val told = events
        letGo()
        if (early && !failed) told?.onStoppedEarly()
        told?.onEnded(durationMs, failed)
    }

    private fun letGo() {
        AVAudioSession.sharedInstance().setActive(false, AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, null)
        self?.dispose()
        self = null
        events = null
        VaultCrypto.wipe(frame)
    }

    private companion object {
        const val SAMPLES_PER_PACKET = 1024

        /** ADTS allows a frame of 8191 bytes. */
        const val MAX_FRAME_BYTES = 8191

        /** About an eighth of a second of AAC each. */
        const val BUFFER_BYTES = 1536
        const val BUFFERS = 6
        const val LEVEL_MS = 50L
    }
}
