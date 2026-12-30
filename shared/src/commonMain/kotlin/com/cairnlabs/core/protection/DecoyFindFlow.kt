package com.cairnlabs.core.protection

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.engine.v2.NoDecoyException
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.engine.v2.adoptDecoy
import com.cairnlabs.core.unlock.AttemptCounter
import com.cairnlabs.core.unlock.AutoWipe
import com.cairnlabs.core.unlock.NewSecretCheck
import com.cairnlabs.core.unlock.UnlockKind
import com.cairnlabs.core.unlock.UnlockKindStore
import com.cairnlabs.core.unlock.UnlockPlatform

enum class FindStep {
    ENTER,

    /** One Argon2id, as an unlock, counted as one. */
    CHECKING,

    /** The decoy is this vault's again. */
    FOUND,
}

/**
 * After a repair that lost the index (spec §10.4, W-12; P15.1): **take a decoy
 * back** by entering its pattern or PIN ([adoptDecoy]). Offered only in the
 * session of that repair ([ProtectionModel] `MAY_BE_LOST`).
 *
 * **"Start again" is not offered** (P15.1 fix round, review I2): §10.4 lets it
 * claim the other areas, and a repaired area cannot tell whether it is the
 * first vault or a decoy, so in a decoy that claim could later overwrite the
 * vault above it. A question for Owner.
 *
 * Each try is **counted like an unlock guess** ([NewSecretCheck]): an entry
 * that finds no decoy stays counted, with the unlock screen's delays and
 * auto-wipe; a found one puts the count back. The engine never adopts an area
 * above this one (review I1); that reads as "no decoy".
 *
 * The entered secret is a [SecretBytes], closed as soon as it is tried. Main
 * thread; the work runs through [worker].
 */
class DecoyFindFlow(
    private val vault: UnlockedVaultV2,
    store: VaultStoreV2,
    kindStore: UnlockKindStore,
    private val platform: UnlockPlatform,
    private val worker: (() -> Unit) -> Unit,
    private val main: (() -> Unit) -> Unit,
    onDamaged: () -> Unit,
    autoWipe: AutoWipe = AutoWipe.Off,
    /** Main thread: the last counted try erased everything (the auto-wipe); the app locks. */
    private val onErased: () -> Unit = {},
) {
    /** The decoy may use either kind; the pad starts on the one the unlock screen shows. */
    var pad by mutableStateOf(kindStore.read() ?: UnlockKind.PATTERN)
        private set

    var step by mutableStateOf(FindStep.ENTER)
        private set

    /** The last entry opened no decoy of this vault's. */
    var notFound by mutableStateOf(false)
        private set

    /** The Keystore was busy, or the write failed: nothing changed, try again. */
    var tryAgain by mutableStateOf(false)
        private set

    val status = NewSecretCheck.Status(platform.lockoutClock)

    private val gate = NewSecretCheck(AttemptCounter(store, platform.lockoutClock, onDamaged), autoWipe)

    /** Reads the counter, so a wait already running shows from the start. */
    fun start() {
        worker {
            val now = gate.current() ?: return@worker
            val armed = gate.wipeArmed()
            main { status.show(now, armed) }
        }
    }

    fun switchPad() {
        if (step != FindStep.ENTER) return
        pad = if (pad == UnlockKind.PATTERN) UnlockKind.PIN else UnlockKind.PATTERN
    }

    /** Takes ownership of [secret]. */
    fun submit(secret: SecretBytes) {
        if (step != FindStep.ENTER || status.remainingMs() > 0) {
            secret.close()
            return
        }
        step = FindStep.CHECKING
        notFound = false
        tryAgain = false
        worker {
            val outcome: () -> Unit = try {
                val result = gate.check {
                    try {
                        secret.use { vault.adoptDecoy(it, platform.existingDeviceKey()) }
                        false
                    } catch (_: NoDecoyException) {
                        true
                    }
                }
                val armed = gate.wipeArmed()
                when (result) {
                    is NewSecretCheck.Outcome.Accepted -> ({ status.show(result.state, armed); step = FindStep.FOUND })
                    is NewSecretCheck.Outcome.Refused -> ({ status.show(result.state, armed); notFound = true; step = FindStep.ENTER })
                    is NewSecretCheck.Outcome.Waiting -> ({ status.show(result.state, armed); step = FindStep.ENTER })
                    is NewSecretCheck.Outcome.Erased -> ({ onErased() })
                    is NewSecretCheck.Outcome.Failed -> ({ status.show(result.state, armed); tryAgain = true; step = FindStep.ENTER })
                }
            } catch (_: Exception) {
                ({ tryAgain = true; step = FindStep.ENTER })
            } finally {
                secret.close()
            }
            main(outcome)
        }
    }

    companion object {
        const val NOT_FOUND = "No decoy opens with that. Check it and try again."
    }
}
