package com.cairnlabs.core.crypto

/**
 * Only so a PC that is not a Mac can check that the iPhone code compiles: the real one needs a C binding that only a
 * Mac can build. No iPhone app can be linked here, so this never runs; it refuses rather than return a wrong key.
 */
internal actual object Argon2id {
    actual fun derive(outLen: Int, password: ByteArray, salt: ByteArray, opsLimit: Long, memLimit: Long, algorithm: Int): ByteArray =
        throw UnsupportedOperationException("Argon2id for iPhone is only built on a Mac")
}
