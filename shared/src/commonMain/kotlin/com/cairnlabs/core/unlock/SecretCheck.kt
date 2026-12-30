package com.cairnlabs.core.unlock

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.AttemptsState

/**
 * The open area's pattern or PIN once more, before something that cannot be taken back (Owner 2026-12-27: deleting a backup from Google Drive).
 * As before a change in Settings and before the recovery words: every guess is counted as on the unlock screen ([AttemptCounter]), a running delay is kept,
 * and the fingerprint is never taken. It opens nothing and changes nothing; [onRight] runs once, on the main thread, unless [dispose] came first or the
 * vault locked.
 *
 * Main thread; the check runs on [worker].
 */
class SecretCheck(
    store: VaultStoreV2,
    kindStore: UnlockKindStore,
    private val platform: UnlockPlatform,
    private val vault: UnlockedVaultV2,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    onDamaged: () -> Unit,
) : CurrentSecretAsk {

    override var currentPad by mutableStateOf(kindStore.read() ?: UnlockKind.PATTERN)
        private set
    override var checking by mutableStateOf(false)
        private set
    override var wrong by mutableStateOf(false)
        private set
    override var tryAgain by mutableStateOf(false)
        private set
    override var failedAttempts by mutableStateOf(0L)
        private set

    private val counter = AttemptCounter(store, platform.lockoutClock, onDamaged)
    private var lockoutEndsAt by mutableStateOf(0L)
    private var onRight: (() -> Unit)? = null

    override fun remainingMs(): Long = (lockoutEndsAt - platform.lockoutClock.sinceBootMs()).coerceAtLeast(0)

    /** A delay that is still running is shown from the start. */
    fun start(onRight: () -> Unit) {
        this.onRight = onRight
        worker {
            val now = runCatching { counter.current() }.getOrNull() ?: return@worker
            main { show(now.state) }
        }
    }

    override fun switchCurrentPad() {
        if (checking) return
        currentPad = if (currentPad == UnlockKind.PATTERN) UnlockKind.PIN else UnlockKind.PATTERN
        wrong = false
        tryAgain = false
    }

    override fun submitCurrent(secret: SecretBytes) {
        if (onRight == null || checking || remainingMs() > 0) {
            secret.close()
            return
        }
        checking = true
        wrong = false
        tryAgain = false
        worker {
            val outcome: () -> Unit = try {
                when (val r = counter.guess { secret.use { vault.checkUnlockSecret(it, platform.existingDeviceKey()) } }) {
                    is AttemptCounter.Result.Opened -> ({ show(r.state); right() })
                    is AttemptCounter.Result.Wrong -> ({ show(r.state); wrong = true })
                    is AttemptCounter.Result.Refused -> ({ show(r.state) })
                    is AttemptCounter.Result.NotAGuess -> ({ show(r.state); tryAgain = true })
                }
            } catch (_: Exception) {
                ({ tryAgain = true })
            } finally {
                secret.close()
            }
            main {
                checking = false
                outcome()
            }
        }
    }

    private fun right() {
        val then = onRight ?: return
        onRight = null
        if (!vault.isLocked) then()
    }

    /** Back, or the page is gone: a right answer that is still on its way does nothing any more. */
    fun dispose() {
        onRight = null
    }

    private fun show(state: AttemptsState.Known) {
        failedAttempts = state.failedAttempts
        lockoutEndsAt = if (state.lockoutMs == 0L) 0 else state.lockoutStartedAt + state.lockoutMs
    }
}

/**
 * What stands between a page and a delete that needs the pattern or PIN. The page draws its pad while [ask] is there, with [cancel] for Back; nothing has begun
 * until then. [on] false: it is not asked for, and everything goes on as ever. On, and [make] gives no check: the delete does not happen.
 *
 * Main thread.
 */
class SecretGate(private val on: Boolean, private val make: () -> SecretCheck?) {
    var ask by mutableStateOf<SecretCheck?>(null)
        private set

    val isOn: Boolean get() = on

    /** [then] once the secret was right. False when it cannot be asked for; [then] never runs then. */
    fun before(then: () -> Unit): Boolean {
        if (!on) {
            then()
            return true
        }
        cancel()
        val check = make() ?: return false
        ask = check
        check.start {
            if (ask === check) {
                ask = null
                then()
            }
        }
        return true
    }

    /** Back, the page gone, or a lock. */
    fun cancel() {
        ask?.dispose()
        ask = null
    }
}
