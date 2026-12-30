package com.cairnlabs.core.crypto

import com.ionspin.kotlin.crypto.LibsodiumInitializer
import com.cairnlabs.core.pwhash.crypto_pwhash
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned

/**
 * `crypto_pwhash` with a `ByteArray` password, through `nativeInterop/cinterop/vaultPwhash.def`. The arrays are
 * pinned and read in place: no copy of the password is made.
 */
@OptIn(ExperimentalForeignApi::class)
internal actual object Argon2id {

    actual fun derive(
        outLen: Int,
        password: ByteArray,
        salt: ByteArray,
        opsLimit: Long,
        memLimit: Long,
        algorithm: Int,
    ): ByteArray {
        check(LibsodiumInitializer.isInitialized()) { "VaultCrypto.initialize() must be called before any crypto is used" }
        require(outLen > 0 && salt.isNotEmpty()) { "crypto_pwhash needs an output length and a salt" }
        val out = ByteArray(outLen)
        // An empty array has no first byte to point at; libsodium reads none of it when the length is 0.
        val passwordBytes = if (password.isEmpty()) ByteArray(1) else password
        val result = out.usePinned { o ->
            passwordBytes.usePinned { p ->
                salt.usePinned { s ->
                    crypto_pwhash(
                        o.addressOf(0).reinterpret(), outLen.convert(),
                        p.addressOf(0).reinterpret(), password.size.convert(),
                        s.addressOf(0).reinterpret(),
                        opsLimit.convert(), memLimit.convert(), algorithm,
                    )
                }
            }
        }
        if (result != 0) {
            VaultCrypto.wipe(out)
            // No inputs in the message (rule 2), as on Android.
            throw IllegalStateException(
                "crypto_pwhash failed (returned $result). The usual cause is a memlimit the device could not allocate.",
            )
        }
        return out
    }
}
