package com.cairnlabs.core.unlock

import android.content.Context
import com.cairnlabs.core.FINGERPRINT_PROMPT_TITLE
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import com.cairnlabs.core.crypto.BiometricKey
import com.cairnlabs.core.crypto.BiometricKeyInvalidatedException
import com.cairnlabs.core.crypto.BiometricSlotDamagedException
import com.cairnlabs.core.crypto.BiometricUnlockPrompt
import com.cairnlabs.core.engine.RollbackDetectedException
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.VaultStoreV2
import com.cairnlabs.core.format.DamagedVaultException
import com.cairnlabs.core.io.VaultFileSystem
import java.util.concurrent.Executor

/**
 * [Fingerprint] on Android: [BiometricKey] and the platform prompt
 * ([BiometricUnlockPrompt]), no new library. Keystore and file work runs on
 * [vaultIo]; the prompt and every callback on the main thread.
 */
class AndroidFingerprint(
    context: Context,
    private val files: VaultFileSystem,
    private val vaultIo: Executor,
) : Fingerprint {

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val prompt = BiometricUnlockPrompt(appContext)

    override fun isAvailable(): Boolean = Build.VERSION.SDK_INT >= 28 && BiometricKey.isAvailable(appContext)

    override fun isOn(): Boolean = runCatching { BiometricKey.exists() }.getOrDefault(false)

    override fun unlock(usePatternLabel: String, onResult: (FingerprintResult) -> Unit): () -> Unit {
        val session = Session()
        vaultIo.execute {
            val store = VaultStoreV2(files)
            val prepared = try {
                val input = store.readFingerprintSlot()
                input to BiometricKey.decryptCipher(input)
            } catch (_: BiometricKeyInvalidatedException) {
                return@execute session.post { onResult(FingerprintResult.TurnedOff) }
            } catch (_: DamagedVaultException) {
                return@execute session.post { onResult(FingerprintResult.VaultDamaged) }
            } catch (_: com.cairnlabs.core.format.v2.DamagedV2Exception) {
                return@execute session.post { onResult(FingerprintResult.VaultDamaged) }
            } catch (_: Exception) {
                return@execute session.post { onResult(FingerprintResult.Failed) }
            }
            val (input, cipher) = prepared
            session.post {
                session.signal = prompt.show(
                    cipher = cipher,
                    // P21 review, question 24: no app name, so the prompt holds under any disguise.
                    title = FINGERPRINT_PROMPT_TITLE,
                    usePatternLabel = usePatternLabel,
                    onAuthorised = { authorised ->
                        vaultIo.execute {
                            val result = try {
                                val plaintext = BiometricKey.open(authorised, input)
                                FingerprintResult.Opened(store.unlockWithFingerprint(plaintext))
                            } catch (_: BiometricSlotDamagedException) {
                                // Slot 2 opens nothing under the key: what a duress erase leaves. W-7: shown
                                // as an enrolment change (P15.2 fix round I2).
                                FingerprintResult.OpensNothing
                            } catch (_: com.cairnlabs.core.engine.v2.FingerprintRefusedException) {
                                // Slot 2 is not the one the opened area recorded (spec v2 §3.4, W-5).
                                FingerprintResult.SlotFailed
                            } catch (_: DamagedVaultException) {
                                FingerprintResult.VaultDamaged
                            } catch (_: com.cairnlabs.core.format.v2.DamagedV2Exception) {
                                FingerprintResult.VaultDamaged
                            } catch (_: RollbackDetectedException) {
                                FingerprintResult.Rollback
                            } catch (_: Exception) {
                                FingerprintResult.Failed
                            }
                            main.post {
                                if (session.cancelled) {
                                    // The screen went away while the vault was opening: close it again.
                                    (result as? FingerprintResult.Opened)?.vault?.lock()
                                } else {
                                    onResult(result)
                                }
                            }
                        }
                    },
                    onEnded = { outcome ->
                        if (!session.cancelled) {
                            onResult(if (outcome is BiometricUnlockPrompt.Outcome.UsePattern) FingerprintResult.UsePattern else FingerprintResult.Ended)
                        }
                    },
                )
            }
        }
        return session::cancel
    }

    override fun turnOn(vault: UnlockedVaultV2, onResult: (FingerprintSetup) -> Unit): () -> Unit {
        val session = Session()
        if (Build.VERSION.SDK_INT < 28) {
            onResult(FingerprintSetup.FAILED)
            return session::cancel
        }
        vaultIo.execute {
            val cipher = try {
                BiometricKey.create()
                BiometricKey.encryptCipher()
            } catch (_: Exception) {
                runCatching { BiometricKey.delete() }
                return@execute session.post { onResult(FingerprintSetup.FAILED) }
            }
            session.post {
                session.signal = prompt.show(
                    cipher = cipher,
                    title = "Turn on fingerprint unlock",
                    usePatternLabel = "Cancel",
                    onAuthorised = { authorised ->
                        vaultIo.execute {
                            // P4.7's order: the key exists first, then the slot; a failure removes the key.
                            val ok = try {
                                vault.enableFingerprint(BiometricKey.sealWith(authorised))
                                true
                            } catch (_: Exception) {
                                runCatching { BiometricKey.delete() }
                                false
                            }
                            main.post { onResult(if (ok) FingerprintSetup.ON else FingerprintSetup.FAILED) }
                        }
                    },
                    onEnded = {
                        vaultIo.execute { runCatching { BiometricKey.delete() } }
                        if (!session.cancelled) onResult(FingerprintSetup.CANCELLED)
                    },
                )
            }
        }
        return session::cancel
    }

    override fun turnOff(vault: UnlockedVaultV2, onDone: () -> Unit) {
        vaultIo.execute {
            // Slot first, then the key. If the slot cannot be cleared (the vault
            // locked), deleting the key still leaves it unopenable.
            runCatching { vault.disableFingerprint() }
            runCatching { BiometricKey.delete() }
            main.post(onDone)
        }
    }

    override fun lockdown() {
        // The key first, here: from then on the fingerprint opens nothing and is not offered, whatever the
        // worker is busy with. Then slot 2 random, with no vault open (the lock does not wait for it).
        runCatching { BiometricKey.delete() }
        vaultIo.execute { runCatching { VaultStoreV2(files).clearFingerprintSlot() } }
    }

    /** One prompt's life: cancelled by the screen, or not. Main thread. */
    private inner class Session {
        var cancelled = false
        var signal: CancellationSignal? = null

        fun post(block: () -> Unit) {
            main.post { if (!cancelled) block() }
        }

        fun cancel() {
            cancelled = true
            signal?.cancel()
        }
    }
}
