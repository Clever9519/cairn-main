package com.cairnlabs.core.format

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.Crc32

/** What `vault.attempts` says, or that it cannot be trusted. */
sealed interface AttemptsState {

    /**
     * A well-formed counter (spec §8, version 2). A lockout is measured in
     * time since boot, never wall-clock time, so changing the phone's clock
     * does nothing (finding N-6).
     *
     * @property failedAttempts counted failures since the last successful unlock.
     * @property bootCount the boot the lockout was started in, or 0 if the phone
     *   would not say. See [Lockout].
     * @property lockoutStartedAt milliseconds since that boot when the lockout started.
     * @property lockoutMs how long it lasts; 0 means no lockout.
     */
    data class Known(
        val failedAttempts: Long,
        val bootCount: Long = 0,
        val lockoutStartedAt: Long = 0,
        val lockoutMs: Long = 0,
    ) : AttemptsState {
        init {
            require(failedAttempts in 0..U32_MAX) { "failed_attempts is a u32" }
            require(bootCount in 0..U32_MAX) { "boot_count is a u32" }
            require(lockoutStartedAt >= 0) { "lockout_started_at is time since boot" }
            require(lockoutMs in 0..U32_MAX) { "lockout_ms is a u32" }
        }
    }

    /**
     * Absent, the wrong size, the wrong magic, a bad checksum, an old
     * version, or written by a newer app. Spec §8: **fail closed.** P5.3
     * must treat this as the maximum failed count and the longest lockout
     * step, and say the lockout state was damaged. It is never treated as
     * zero, and it never counts toward the auto-wipe.
     */
    data object Damaged : AttemptsState
}

private const val U32_MAX = 0xFFFF_FFFFL

/**
 * `vault.attempts`, spec §8, version 2: 32 bytes, unsealed and
 * unauthenticated by necessity, because the lockout must be enforced before
 * any key exists. The CRC catches corruption only; it is not a security
 * control.
 */
object VaultAttemptsCodec {

    const val SIZE = 32
    const val VERSION = 2
    const val MIN_READER_VERSION = 2
    const val READER_VERSION = 2
    val MAGIC: ByteArray = byteArrayOf(0x56, 0x41, 0x54) // "VAT"

    private const val CRC_COVERED_BYTES = 28

    fun encode(state: AttemptsState.Known): ByteArray {
        val out = ByteArray(SIZE)
        MAGIC.copyInto(out, 0)
        out[3] = VERSION.toByte()
        out[4] = MIN_READER_VERSION.toByte()
        VaultCrypto.u32(state.failedAttempts).copyInto(out, 8)
        VaultCrypto.u32(state.bootCount).copyInto(out, 12)
        VaultCrypto.i64(state.lockoutStartedAt).copyInto(out, 16)
        VaultCrypto.u32(state.lockoutMs).copyInto(out, 24)
        VaultCrypto.u32(Crc32.of(out, 0, CRC_COVERED_BYTES)).copyInto(out, CRC_COVERED_BYTES)
        return out
    }

    /**
     * Never throws. Anything but a well-formed version 2 file is
     * [AttemptsState.Damaged], including version 1 (never released; it held
     * a wall-clock time) and a file from a newer app: an unreadable counter
     * must lock, not unlock (spec §8).
     */
    fun decode(bytes: ByteArray?): AttemptsState {
        if (bytes == null || bytes.size != SIZE) return AttemptsState.Damaged
        if (!bytes.copyOf(3).contentEquals(MAGIC)) return AttemptsState.Damaged
        if (VaultCrypto.readU32(bytes, CRC_COVERED_BYTES) != Crc32.of(bytes, 0, CRC_COVERED_BYTES)) {
            return AttemptsState.Damaged
        }
        val minReader = bytes[4].toInt() and 0xFF
        if (minReader < MIN_READER_VERSION || minReader > READER_VERSION) return AttemptsState.Damaged
        val startedAt = VaultCrypto.readU64(bytes, 16)
        if (startedAt < 0) return AttemptsState.Damaged
        return AttemptsState.Known(
            failedAttempts = VaultCrypto.readU32(bytes, 8),
            bootCount = VaultCrypto.readU32(bytes, 12),
            lockoutStartedAt = startedAt,
            lockoutMs = VaultCrypto.readU32(bytes, 24),
        )
    }

    val ZERO = AttemptsState.Known(failedAttempts = 0)
}

/**
 * The two clocks a lockout may use (spec §8). Neither can be changed from
 * Settings, which is the point: wall-clock time can, and is not used.
 */
interface LockoutClock {
    /** Milliseconds since boot. Android: `SystemClock.elapsedRealtime()`. */
    fun sinceBootMs(): Long

    /**
     * How many times the phone has booted, or null if it will not say.
     * Android: `Settings.Global.BOOT_COUNT`, which needs no permission.
     */
    fun bootCount(): Long?
}

/** How long is left, and the state to write first if the delay was restarted. */
data class LockoutStatus(
    val remainingMs: Long,
    /** Non-null when the phone rebooted during a lockout: write this, then wait. */
    val restarted: AttemptsState.Known?,
)

/**
 * Lockout arithmetic for P5.3 (spec §8, finding N-6). P5.3 decides how long
 * each step is; this only measures time, and only with [LockoutClock].
 *
 * **A reboot restarts the delay in full.** Time since boot starts again at
 * zero, so a delay started before a reboot cannot be measured after it. It is
 * restarted from now rather than forgotten, so rebooting never shortens a
 * lockout; at worst it lengthens it. A reboot is seen when the boot count
 * differs, or when time since boot is less than when the lockout started (the
 * only check left if the phone will not give a boot count).
 */
object Lockout {

    /** A new lockout of [durationMs] starting now, after [failedAttempts] failures. Write it before evaluating the guess (§8 rule 1). */
    fun start(failedAttempts: Long, durationMs: Long, clock: LockoutClock): AttemptsState.Known =
        AttemptsState.Known(
            failedAttempts = failedAttempts,
            bootCount = clock.bootCount() ?: 0,
            lockoutStartedAt = clock.sinceBootMs(),
            lockoutMs = durationMs,
        )

    fun status(state: AttemptsState.Known, clock: LockoutClock): LockoutStatus {
        if (state.lockoutMs == 0L) return LockoutStatus(0, null)
        val now = clock.sinceBootMs()
        val boot = clock.bootCount()
        val bootChanged = state.bootCount != 0L && boot != null && boot != state.bootCount
        if (bootChanged || now < state.lockoutStartedAt) {
            val restarted = state.copy(bootCount = boot ?: 0, lockoutStartedAt = now)
            return LockoutStatus(state.lockoutMs, restarted)
        }
        val left = state.lockoutStartedAt + state.lockoutMs - now
        return LockoutStatus(left.coerceIn(0, state.lockoutMs), null)
    }
}
