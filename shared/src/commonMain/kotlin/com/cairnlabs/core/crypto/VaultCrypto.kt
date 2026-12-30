@file:OptIn(ExperimentalUnsignedTypes::class)

package com.cairnlabs.core.crypto

import com.ionspin.kotlin.crypto.LibsodiumInitializer
import com.ionspin.kotlin.crypto.aead.AeadCorrupedOrTamperedDataException
import com.ionspin.kotlin.crypto.aead.AuthenticatedEncryptionWithAssociatedData
import com.ionspin.kotlin.crypto.box.Box
import com.ionspin.kotlin.crypto.box.BoxCorruptedOrTamperedDataException
import com.ionspin.kotlin.crypto.generichash.GenericHash
import com.ionspin.kotlin.crypto.generichash.GenericHashState
import com.ionspin.kotlin.crypto.hash.Hash
import com.ionspin.kotlin.crypto.kdf.Kdf
import com.ionspin.kotlin.crypto.pwhash.crypto_pwhash_argon2id_ALG_ARGON2ID13
import com.ionspin.kotlin.crypto.util.LibsodiumRandom
import com.ionspin.kotlin.crypto.util.LibsodiumUtil

/**
 * Every cryptographic operation in the vault, and the only code that touches
 * libsodium (CLAUDE.md: "libsodium ... used ONLY inside the VaultCrypto class").
 *
 * The one exception is [Argon2id], which is `internal`, lives beside this class,
 * and exists solely because the password parameter needs a platform-specific FFI
 * signature that `commonMain` cannot declare. Together these two files are the
 * boundary; nothing outside this module can reach either, because `shared`
 * depends on the bindings with `implementation`.
 *
 * **This class implements docs/VAULT_FORMAT.md, which is frozen.** Where the two
 * disagree, the code is wrong. Nothing here may be changed to make calling code
 * tidier — spec §15 governs, and changing a domain string or a derivation makes
 * every existing vault unopenable.
 *
 * ### The UByteArray boundary
 *
 * The bindings speak `UByteArray`; this project speaks `ByteArray`, because
 * CLAUDE.md rule 2 is written in terms of `ByteArray` and because wiping needs a
 * single authoritative copy. The conversion is always `asUByteArray()` and
 * `asByteArray()`, which are **views over the same backing array**, never
 * `toUByteArray()` or `toByteArray()`, which copy. A copy here would strand key
 * material on the heap where [SecretBytes.close] cannot reach it, which is
 * exactly the failure P1.3 flagged and left for this step.
 */
object VaultCrypto {

    // ---- Sizes, from the libsodium constants. docs/VAULT_FORMAT.md §0. -----

    /** `crypto_aead_xchacha20poly1305_ietf_KEYBYTES`, `crypto_kdf_KEYBYTES`. */
    const val KEY_BYTES = 32

    /** `crypto_aead_xchacha20poly1305_ietf_NPUBBYTES`. */
    const val NONCE_BYTES = 24

    /** `crypto_aead_xchacha20poly1305_ietf_ABYTES`. */
    const val TAG_BYTES = 16

    /** `crypto_pwhash_SALTBYTES`. */
    const val SALT_BYTES = 16

    /** A sealed 32-byte key: spec §2.2 and §5.1 both store exactly this many. */
    const val WRAPPED_KEY_BYTES = KEY_BYTES + TAG_BYTES

    /** `crypto_generichash_BYTES`, the output size used for every anchor hash. */
    const val HASH_BYTES = 32

    /** Spec §2.1. */
    const val VAULT_ID_BYTES = 16

    /** [hardwareSecretInput]'s size: the 29-byte domain, `vault_id` and `pattern_key`. Spec §3.3, §25.1. */
    const val HW_SECRET_INPUT_BYTES = 29 + VAULT_ID_BYTES + KEY_BYTES

    /** Spec §25.1: how many point candidates `c_i` are made, every time. */
    const val HW_POINT_CANDIDATES = 128

    /** [hwPointCandidates]'s buffer: [HW_POINT_CANDIDATES] candidates of [HASH_BYTES] each. */
    const val HW_POINT_CANDIDATES_BYTES = HW_POINT_CANDIDATES * HASH_BYTES

    // ---- Argon2id bounds. Spec §2.1, a hard format constraint. -------------

    /** 19 MiB, the OWASP floor. */
    const val MEMLIMIT_MIN = 19_922_944L

    /** 64 MiB. Also the default. See spec §2.1 for why this is a ceiling. */
    const val MEMLIMIT_MAX = 67_108_864L

    const val OPSLIMIT_MIN = 2L

    /**
     * 64 passes. Spec §2.1: an unbounded `opslimit` from a hostile header is a
     * hang, as an unbounded `memlimit` is a crash.
     */
    const val OPSLIMIT_MAX = 64L

    /**
     * `crypto_pwhash_ALG_ARGON2ID13`, taken from the bindings rather than
     * written as a literal. Spec §2.1's `kdf_algorithm_id` of 1 means this
     * algorithm; the two are not the same number and must not be confused.
     */
    val ARGON2ID_ALGORITHM: Int get() = crypto_pwhash_argon2id_ALG_ARGON2ID13

    /** Spec §2.1: `kdf_algorithm_id` = 1 selects Argon2id via `crypto_pwhash`. */
    const val KDF_ALGORITHM_ID_ARGON2ID = 1

    /** The default starting point, which is also the memory ceiling. */
    const val MEMLIMIT_DEFAULT = MEMLIMIT_MAX
    const val OPSLIMIT_DEFAULT = 3L

    // ---- Domain separation. Spec §0: exact ASCII, no NUL. ------------------

    /** Exactly `crypto_kdf_CONTEXTBYTES` = 8 bytes. Spec §3.5. */
    const val KDF_CONTEXT = "vaultkdf"

    private const val DOMAIN_SLOT = "vault/slot/v1"
    private const val DOMAIN_BIOSLOT = "vault/bioslot/v1"
    private const val DOMAIN_UNLOCK = "vault/unlock/v2"
    private const val DOMAIN_HW_SECRET = "com.cairn.studio/hw-secret/v1"
    private const val DOMAIN_HW_POINT_P256 = "com.cairn.studio/hw-point-p256/v1"
    private const val DOMAIN_HW_SECRET_P256 = "com.cairn.studio/hw-secret-p256/v1"
    private const val DOMAIN_FILE_KEY = "vault/filekey/v1"
    private const val DOMAIN_THUMB_KEY = "vault/thumbkey/v1"
    private const val DOMAIN_BLOB_CHUNK = "vault/blob/v1"
    private const val DOMAIN_THUMB_CHUNK = "vault/thumb/v1"
    private const val DOMAIN_MANIFEST = "vault/manifest/v1"
    private const val DOMAIN_STATE = "vault/state/v1"

    /** Spec §5.1: `item_id`, also the container's filename in hex. */
    const val ITEM_ID_BYTES = 16

    /** Spec §5.1: `nonce_prefix`. The chunk index fills the other 8 nonce bytes. */
    const val NONCE_PREFIX_BYTES = 16

    /** Spec §3.5. Ids are never recycled. 5 and 6 exist from format v2 (v2 spec §7). */
    enum class SubKey(val id: Int) {
        INDEX(1),
        FILE(2),
        THUMB(3),
        STATE(4),

        /** v2 §7, §16.1: the seed of the area's inbox key pair. */
        INBOX_SEED(5),

        /** v2 §7, §17: seals a backup's info record. */
        BACKUP_INFO(6),

        /** v2 §26.3 (P34, approved 2026-12-17): seals every device record of a v2 backup set. */
        SYNC(7),
    }

    /** v2 §18: exactly 8 bytes, the share file's own `crypto_kdf` context. */
    const val SHARE_KDF_CONTEXT = "vaultshr"

    /** v2 §18. Sub-keys of a share file's `share_key`, under [SHARE_KDF_CONTEXT]. */
    enum class ShareSubKey(val id: Int) {
        INDEX(1),
        FILE(2),
        THUMB(3),
    }

    // ---- Sealed box sizes. v2 §0 (D1a). ------------------------------------

    /** `crypto_box_PUBLICKEYBYTES`. */
    const val BOX_PUBLIC_KEY_BYTES = 32

    /** `crypto_box_SECRETKEYBYTES`. */
    const val BOX_SECRET_KEY_BYTES = 32

    /** `crypto_box_SEEDBYTES`. */
    const val BOX_SEED_BYTES = 32

    /** `crypto_box_SEALBYTES`: the ephemeral public key (32) and the MAC (16). */
    const val SEALED_BOX_OVERHEAD = 48

    // ---- Lifecycle ---------------------------------------------------------

    /**
     * Loads libsodium. Must be called before anything else here, from
     * `Application.onCreate` on Android.
     *
     * Synchronous on every target this project has: the callback form loads the
     * library and calls `sodium_init()` before returning, so no coroutine scope
     * is needed at start-up.
     */
    fun initialize() {
        if (!LibsodiumInitializer.isInitialized()) {
            LibsodiumInitializer.initializeWithCallback { }
        }
    }

    val isReady: Boolean get() = LibsodiumInitializer.isInitialized()

    // ---- Random ------------------------------------------------------------

    /** `randombytes_buf`. Spec §0: never any other source of randomness. */
    fun randomBytes(size: Int): ByteArray {
        require(size >= 0) { "size must not be negative" }
        if (size == 0) return ByteArray(0)
        return LibsodiumRandom.buf(size).asByteArray()
    }

    /**
     * `randombytes_buf_deterministic`: [size] bytes fixed by a 32-byte [seed].
     * **Test vectors only** (spec §12). Larger sizes extend the same stream, so
     * a shorter output is a prefix of a longer one. `internal` so no other
     * module can use it in place of real randomness.
     */
    internal fun randomBytesDeterministic(size: Int, seed: ByteArray): ByteArray {
        require(seed.size == 32) { "seed must be 32 bytes" }
        return LibsodiumRandom.bufDeterministic(size, seed.asUByteArray()).asByteArray()
    }

    /** A fresh random key, owned by the returned [SecretBytes]. */
    fun randomKey(): SecretBytes = SecretBytes.adopt(randomBytes(KEY_BYTES))

    /** A fresh nonce. Spec §0 requires one per write, never reused. */
    fun randomNonce(): ByteArray = randomBytes(NONCE_BYTES)

    // ---- Argon2id ----------------------------------------------------------

    /**
     * Argon2id, with the parameter bounds of spec §2.1 enforced.
     *
     * **The bounds are checked before the call, not after**, because neither
     * parameter can be authenticated before it is used — each is an input to
     * deriving the very key that would verify it — so an unbounded `memLimit`
     * from a hostile header is an out-of-memory kill on sight, and an unbounded
     * `opsLimit` is a hang.
     *
     * [password] is read and not retained; the caller still owns it and must
     * wipe it.
     */
    fun deriveKeyFromPassword(
        password: ByteArray,
        salt: ByteArray,
        opsLimit: Long,
        memLimit: Long,
    ): SecretBytes {
        require(salt.size == SALT_BYTES) {
            "salt must be exactly $SALT_BYTES bytes, was ${salt.size}"
        }
        require(opsLimit in OPSLIMIT_MIN..OPSLIMIT_MAX) {
            "opslimit $opsLimit is outside the format bounds $OPSLIMIT_MIN..$OPSLIMIT_MAX (spec §2.1)"
        }
        require(memLimit in MEMLIMIT_MIN..MEMLIMIT_MAX) {
            "memlimit $memLimit is outside the format bounds " +
                "$MEMLIMIT_MIN..$MEMLIMIT_MAX (spec §2.1). A vault outside them " +
                "may be unopenable on another device, and an unbounded value is " +
                "an out-of-memory kill."
        }
        passwordDerivations++
        return argon2idUnbounded(password, salt, opsLimit, memLimit, KEY_BYTES)
    }

    /**
     * How many times [deriveKeyFromPassword] has run in this process, so the
     * tests can count Argon2id per unlock (P15.1 behaviour 7: a decoy's unlock
     * runs exactly the parent's). A plain counter: it reads and changes nothing
     * that is derived, and nothing outside the tests reads it.
     */
    @kotlin.concurrent.Volatile
    internal var passwordDerivations: Long = 0L
        private set

    /**
     * Argon2id with **no bounds checking**, for test vectors only.
     *
     * Spec §12: the vectors deliberately use parameters far below the floor so
     * the suite is fast, which is sound precisely because parameters live in the
     * header. That bypass must never be reachable from production code, so this
     * is `internal` — `androidApp` is a separate Gradle module and cannot see it.
     */
    internal fun argon2idUnbounded(
        password: ByteArray,
        salt: ByteArray,
        opsLimit: Long,
        memLimit: Long,
        outLen: Int,
    ): SecretBytes = SecretBytes.adopt(
        Argon2id.derive(
            outLen = outLen,
            password = password,
            salt = salt,
            opsLimit = opsLimit,
            memLimit = memLimit,
            algorithm = ARGON2ID_ALGORITHM,
        ),
    )

    // ---- Keyed hash and the combine step -----------------------------------

    /**
     * The last step of spec §3.2 (format 2, finding N-4):
     * `crypto_generichash(message = "vault/unlock/v2" || vault_id || pattern_key, key = hardware_secret)`.
     *
     * `pattern_key` is here as well as inside the Keystore HMAC input
     * ([hardwareSecretInput]). The HMAC input is what makes every guess need
     * the device; having it here too means the pattern binds the unlock key
     * directly, so a Keystore that ignored part of its input could not make
     * every pattern open the vault. The message holds key material and is
     * wiped before this returns.
     */
    fun deriveUnlockKey(hardwareSecret: SecretBytes, vaultId: ByteArray, patternKey: SecretBytes): SecretBytes {
        requireVaultId(vaultId)
        require(patternKey.size == KEY_BYTES) {
            "patternKey must be $KEY_BYTES bytes, was ${patternKey.size}"
        }
        val prefix = DOMAIN_UNLOCK.encodeToByteArray()
        val message = ByteArray(prefix.size + vaultId.size + KEY_BYTES)
        try {
            prefix.copyInto(message, 0)
            vaultId.copyInto(message, prefix.size)
            patternKey.use { it.copyInto(message, prefix.size + vaultId.size) }
            return keyedHash(message = message, key = hardwareSecret, outLen = KEY_BYTES)
        } finally {
            wipe(message)
        }
    }

    /**
     * The input the Android Keystore HMAC-SHA256 key is asked to authenticate,
     * per spec §3.3:
     * `"com.cairn.studio/hw-secret/v1" || vault_id || pattern_key`.
     *
     * Not secret in itself — the domain string and `vault_id` are both readable
     * from the header — but it contains `pattern_key`, so the returned array is
     * key material and the caller must wipe it.
     *
     * Including `pattern_key` is the whole point: without it the hardware secret
     * would be a constant for the vault's life, and one exfiltrated Keystore
     * query would enable unlimited offline guessing.
     */
    fun hardwareSecretInput(vaultId: ByteArray, patternKey: SecretBytes): ByteArray {
        requireVaultId(vaultId)
        require(patternKey.size == KEY_BYTES) {
            "patternKey must be $KEY_BYTES bytes, was ${patternKey.size}"
        }
        val prefix = DOMAIN_HW_SECRET.encodeToByteArray()
        val out = ByteArray(prefix.size + vaultId.size + patternKey.size)
        prefix.copyInto(out, 0)
        vaultId.copyInto(out, prefix.size)
        patternKey.use { it.copyInto(out, prefix.size + vaultId.size) }
        return out
    }

    /**
     * Spec §25.1, iPhone only: all [HW_POINT_CANDIDATES] point candidates for [input] ([hardwareSecretInput]'s
     * 77 bytes), in one buffer of [HW_POINT_CANDIDATES_BYTES]. Candidate `i` is at `i * 32`:
     * `c_i = BLAKE2b-256("com.cairn.studio/hw-point-p256/v1" || u8(i) || input)`.
     *
     * Every candidate is made on every call. Which one is a valid point is not decided here: the app does no
     * curve maths (CLAUDE.md rule 1 on iPhone), CryptoKit does. **Every `c_i` is key material** (one of them lets a
     * PIN be tested without the Enclave): the caller wipes the buffer. [input] is read, not kept and not wiped;
     * the temporaries made here are wiped before this returns, and the buffer too if it fails.
     */
    fun hwPointCandidates(input: ByteArray): ByteArray {
        requireHwSecretInput(input)
        val domain = DOMAIN_HW_POINT_P256.encodeToByteArray()
        val message = ByteArray(domain.size + 1 + input.size)
        val out = ByteArray(HW_POINT_CANDIDATES_BYTES)
        var done = false
        try {
            domain.copyInto(message, 0)
            input.copyInto(message, domain.size + 1)
            for (i in 0 until HW_POINT_CANDIDATES) {
                message[domain.size] = i.toByte()
                val c = GenericHash.genericHash(message.asUByteArray(), HASH_BYTES).asByteArray()
                try {
                    c.copyInto(out, i * HASH_BYTES)
                } finally {
                    wipe(c)
                }
            }
            done = true
            return out
        } finally {
            wipe(message)
            if (!done) wipe(out)
        }
    }

    /**
     * Spec §25.1, iPhone only: `hardware_secret = BLAKE2b-256(key = Z, message =
     * "com.cairn.studio/hw-secret-p256/v1" || c_j || input)`, where [z] is the 32-byte x-coordinate the Secure
     * Enclave returned for the first valid candidate [cj], and [input] is [hardwareSecretInput]'s 77 bytes.
     *
     * The three arrays are read, not kept and not wiped: the caller owns and wipes them. The message, which holds
     * `c_j` and `input`, is wiped before this returns.
     */
    fun hardwareSecretP256(z: ByteArray, cj: ByteArray, input: ByteArray): SecretBytes {
        require(z.size == KEY_BYTES) { "Z must be $KEY_BYTES bytes, was ${z.size}" }
        require(cj.size == HASH_BYTES) { "c_j must be $HASH_BYTES bytes, was ${cj.size}" }
        requireHwSecretInput(input)
        val domain = DOMAIN_HW_SECRET_P256.encodeToByteArray()
        val message = ByteArray(domain.size + cj.size + input.size)
        try {
            domain.copyInto(message, 0)
            cj.copyInto(message, domain.size)
            input.copyInto(message, domain.size + cj.size)
            val out = GenericHash.genericHash(message.asUByteArray(), HASH_BYTES, z.asUByteArray())
            return SecretBytes.adopt(out.asByteArray())
        } finally {
            wipe(message)
        }
    }

    /** Keyed BLAKE2b. A PRF: neither input is recoverable from the output. */
    fun keyedHash(message: ByteArray, key: SecretBytes, outLen: Int = HASH_BYTES): SecretBytes {
        require(key.size in 16..64) {
            "BLAKE2b key must be 16..64 bytes, was ${key.size}"
        }
        val out = key.use { k ->
            GenericHash.genericHash(message.asUByteArray(), outLen, k.asUByteArray())
        }
        return SecretBytes.adopt(out.asByteArray())
    }

    /**
     * Unkeyed BLAKE2b, 32 bytes. Used for the anchors in spec §7 and the backup
     * trailer in §10, which authenticate ciphertext the holder already has and
     * are therefore not secret.
     */
    fun hash(data: ByteArray): ByteArray =
        GenericHash.genericHash(data.asUByteArray(), HASH_BYTES).asByteArray()

    /**
     * Unkeyed 32-byte BLAKE2b over data fed in pieces: the same result as
     * [hash] over the concatenation. For the backup trailer (§10), which covers
     * a file far too large to hold in memory.
     */
    fun streamingHash(): StreamingHash = StreamingHash(GenericHash.genericHashInit(HASH_BYTES))

    class StreamingHash internal constructor(private val state: GenericHashState) {
        private var finished = false

        fun update(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
            check(!finished) { "hash already finished" }
            if (length == 0) return
            val piece = if (offset == 0 && length == bytes.size) bytes else bytes.copyOfRange(offset, offset + length)
            GenericHash.genericHashUpdate(state, piece.asUByteArray())
        }

        fun finish(): ByteArray {
            check(!finished) { "hash already finished" }
            finished = true
            return GenericHash.genericHashFinal(state).asByteArray()
        }
    }

    /**
     * `crypto_hash_sha256`. **Only for the BIP-39 checksum** of spec §3.4, which
     * fixes SHA-256 (the two uses of [streamingSha256] are its own); everything else in the format hashes with BLAKE2b.
     *
     * The output is derived from whatever was hashed, so when that is key
     * material (recovery entropy) the caller must wipe the result.
     */
    fun sha256(data: ByteArray): ByteArray =
        Hash.sha256(data.asUByteArray()).asByteArray()

    /**
     * `crypto_hash_sha256` over data fed in pieces (v2 §6.3, `capture_sha256`; and
     * §26.14, a sealed piece compared with the fingerprint Google Drive gives): the same result as [sha256] over the concatenation, for an item far too
     * large to hold in memory. Also the iPhone's check of a downloaded Smart
     * model file against its listed SHA-256 (`IosModelDownloader`, iPhone rule 1).
     */
    fun streamingSha256(): StreamingSha256 = StreamingSha256(Hash.sha256Init())

    class StreamingSha256 internal constructor(private val state: com.ionspin.kotlin.crypto.hash.Sha256State) {
        private var finished = false

        fun update(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
            check(!finished) { "hash already finished" }
            if (length == 0) return
            val piece = if (offset == 0 && length == bytes.size) bytes else bytes.copyOfRange(offset, offset + length)
            try {
                Hash.sha256Update(state, piece.asUByteArray())
            } finally {
                if (piece !== bytes) wipe(piece)
            }
        }

        fun finish(): ByteArray {
            check(!finished) { "hash already finished" }
            finished = true
            return Hash.sha256Final(state).asByteArray()
        }
    }

    // ---- Sub-keys ----------------------------------------------------------

    /** `crypto_kdf_derive_from_key` with context `"vaultkdf"`. Spec §3.5. */
    fun deriveSubKey(masterKey: SecretBytes, subKey: SubKey): SecretBytes {
        require(masterKey.size == KEY_BYTES) {
            "master key must be $KEY_BYTES bytes, was ${masterKey.size}"
        }
        val out = masterKey.use { vmk ->
            // (subkeyId: UInt, subkeyLength: Int, context, key) — note the id
            // comes FIRST, which is the reverse of libsodium's own C argument
            // order. Established by compiling against the binding and then by
            // libsodium returning -1 for the other order (a 1-byte sub-key is
            // below crypto_kdf_BYTES_MIN), not by reading a README. Getting it
            // the wrong way round in a frozen format would make every vault
            // written with it unopenable.
            Kdf.deriveFromKey(subKey.id.toUInt(), KEY_BYTES, KDF_CONTEXT, vmk.asUByteArray())
        }
        check(out.size == KEY_BYTES) {
            "crypto_kdf returned ${out.size} bytes, expected $KEY_BYTES — the " +
                "binding's parameter order is not what this code assumes"
        }
        return SecretBytes.adopt(out.asByteArray())
    }

    /**
     * `crypto_kdf_derive_from_key` with context `"vaultshr"` (v2 §18): the
     * share file's sub-keys, so one `share_key` never does three jobs.
     */
    fun deriveShareSubKey(shareKey: SecretBytes, subKey: ShareSubKey): SecretBytes {
        require(shareKey.size == KEY_BYTES) {
            "share key must be $KEY_BYTES bytes, was ${shareKey.size}"
        }
        // Same argument order as deriveSubKey: the id first.
        val out = shareKey.use { k ->
            Kdf.deriveFromKey(subKey.id.toUInt(), KEY_BYTES, SHARE_KDF_CONTEXT, k.asUByteArray())
        }
        check(out.size == KEY_BYTES) { "crypto_kdf returned ${out.size} bytes, expected $KEY_BYTES" }
        return SecretBytes.adopt(out.asByteArray())
    }

    // ---- Sealed box. v2 §16 (D1a): the locked inbox. -----------------------

    /**
     * An X25519 key pair for the inbox (v2 §16.1). The public key is not
     * secret; the secret key is owned here and wiped by [close].
     */
    class BoxKeyPair internal constructor(publicKey: ByteArray, val secretKey: SecretBytes) : AutoCloseable {
        private val publicKeyBytes = publicKey.copyOf()
        val publicKey: ByteArray get() = publicKeyBytes.copyOf()
        override fun close() = secretKey.close()
        override fun toString(): String = "BoxKeyPair(closed=${secretKey.isClosed})"
    }

    /**
     * `crypto_box_seed_keypair`: the inbox key pair from a 32-byte seed
     * (`inbox_seed`, sub-key 5). Derived, never stored, so a repair can
     * rebuild it from the VMK (v2 §16.1). The caller keeps ownership of [seed].
     */
    fun boxSeedKeypair(seed: SecretBytes): BoxKeyPair {
        require(seed.size == BOX_SEED_BYTES) { "a box seed is $BOX_SEED_BYTES bytes, was ${seed.size}" }
        val pair = seed.use { s -> Box.seedKeypair(s.asUByteArray()) }
        check(pair.publicKey.size == BOX_PUBLIC_KEY_BYTES && pair.secretKey.size == BOX_SECRET_KEY_BYTES) {
            "crypto_box_seed_keypair returned keys of the wrong size"
        }
        // asByteArray() is a view: the SecretBytes adopts the only copy.
        return BoxKeyPair(pair.publicKey.asByteArray(), SecretBytes.adopt(pair.secretKey.asByteArray()))
    }

    /**
     * `crypto_box_seal`: [message] sealed to [publicKey], [SEALED_BOX_OVERHEAD]
     * bytes longer. **Not reproducible**: libsodium draws the ephemeral key
     * itself, so the same inputs give different bytes every time (v2 §22).
     * The caller still owns [message] and wipes it.
     */
    fun boxSeal(message: ByteArray, publicKey: ByteArray): ByteArray {
        require(publicKey.size == BOX_PUBLIC_KEY_BYTES) {
            "a box public key is $BOX_PUBLIC_KEY_BYTES bytes, was ${publicKey.size}"
        }
        return Box.seal(message.asUByteArray(), publicKey.asUByteArray()).asByteArray()
    }

    /**
     * `crypto_box_seal_open`. The opened message is returned as [SecretBytes]
     * because every sealed box in the format carries a content key.
     *
     * @throws VaultTamperedException if it was not sealed to this pair, or
     *   any byte differs. Trial opening (v2 §8.2, §16.4) catches it.
     */
    fun boxSealOpen(sealed: ByteArray, keyPair: BoxKeyPair): SecretBytes {
        if (sealed.size < SEALED_BOX_OVERHEAD) throw VaultTamperedException()
        val opened = try {
            keyPair.secretKey.use { sk ->
                Box.sealOpen(sealed.asUByteArray(), keyPair.publicKey.asUByteArray(), sk.asUByteArray())
            }
        } catch (e: BoxCorruptedOrTamperedDataException) {
            // No cause chained and no detail: as open() above.
            throw VaultTamperedException()
        }
        return SecretBytes.adopt(opened.asByteArray())
    }

    // ---- AEAD --------------------------------------------------------------

    /**
     * `crypto_aead_xchacha20poly1305_ietf_encrypt`. Returns
     * `ciphertext || tag`, which is [TAG_BYTES] longer than [plaintext].
     */
    fun seal(
        key: SecretBytes,
        nonce: ByteArray,
        plaintext: ByteArray,
        associatedData: ByteArray,
    ): ByteArray {
        requireKeyAndNonce(key, nonce)
        return key.use { k ->
            AuthenticatedEncryptionWithAssociatedData.xChaCha20Poly1305IetfEncrypt(
                plaintext.asUByteArray(),
                associatedData.asUByteArray(),
                nonce.asUByteArray(),
                k.asUByteArray(),
            ).asByteArray()
        }
    }

    /**
     * `crypto_aead_xchacha20poly1305_ietf_decrypt`.
     *
     * @throws VaultTamperedException if any byte of the ciphertext, tag, nonce,
     *   key or associated data differs. Spec §0: a failed open is always
     *   tampering or a wrong key, never a recoverable condition.
     */
    fun open(
        key: SecretBytes,
        nonce: ByteArray,
        ciphertextAndTag: ByteArray,
        associatedData: ByteArray,
    ): ByteArray {
        requireKeyAndNonce(key, nonce)
        require(ciphertextAndTag.size >= TAG_BYTES) {
            "a sealed value is at least $TAG_BYTES bytes, was ${ciphertextAndTag.size}"
        }
        return try {
            key.use { k ->
                AuthenticatedEncryptionWithAssociatedData.xChaCha20Poly1305IetfDecrypt(
                    ciphertextAndTag.asUByteArray(),
                    associatedData.asUByteArray(),
                    nonce.asUByteArray(),
                    k.asUByteArray(),
                ).asByteArray()
            }
        } catch (e: AeadCorrupedOrTamperedDataException) {
            // Deliberately carries no inputs and does not chain the cause: an
            // exception message is one of the places CLAUDE.md rule 2 forbids
            // key material from reaching, and the library's message is not
            // under our control.
            throw VaultTamperedException()
        }
    }

    // ---- Key wrap ----------------------------------------------------------

    /**
     * Seals a 32-byte key, producing exactly [WRAPPED_KEY_BYTES]. This is what
     * sits in a key slot (spec §2.2) and in an item container's header (§5.1).
     */
    fun wrapKey(
        wrappingKey: SecretBytes,
        nonce: ByteArray,
        keyToWrap: SecretBytes,
        associatedData: ByteArray,
    ): ByteArray {
        require(keyToWrap.size == KEY_BYTES) {
            "the wrapped key must be $KEY_BYTES bytes, was ${keyToWrap.size}"
        }
        val wrapped = keyToWrap.use { seal(wrappingKey, nonce, it, associatedData) }
        check(wrapped.size == WRAPPED_KEY_BYTES) {
            "wrapped key was ${wrapped.size} bytes, expected $WRAPPED_KEY_BYTES"
        }
        return wrapped
    }

    /**
     * Opens a wrapped key. A failure here is how trial decryption across the
     * eight slots of spec §2.2 reports "not this slot", so callers in Phase 4
     * are expected to catch [VaultTamperedException] and move on — it is the
     * one place where a failed open is routine rather than alarming.
     */
    fun unwrapKey(
        wrappingKey: SecretBytes,
        nonce: ByteArray,
        wrapped: ByteArray,
        associatedData: ByteArray,
    ): SecretBytes {
        require(wrapped.size == WRAPPED_KEY_BYTES) {
            "a wrapped key is $WRAPPED_KEY_BYTES bytes, was ${wrapped.size}"
        }
        return SecretBytes.adopt(open(wrappingKey, nonce, wrapped, associatedData))
    }

    // ---- Associated data builders for spec §2, §3 and §5 -------------------
    // The manifest and state builders belong to P4.2.

    /**
     * Spec §2.2, slot layout A:
     * `"vault/slot/v1" || vault_id || u16(i) || salt || u32(ops) || u64(mem)`.
     *
     * The slot index is in here, which is why the backup file has to record the
     * index it used (spec §10) — without it the associated data cannot be
     * rebuilt and the backup cannot be opened at all.
     */
    fun slotAssociatedData(
        vaultId: ByteArray,
        slotIndex: Int,
        salt: ByteArray,
        opsLimit: Long,
        memLimit: Long,
    ): ByteArray {
        requireVaultId(vaultId)
        require(slotIndex in 0..0xFFFF) { "slot index out of range: $slotIndex" }
        require(salt.size == SALT_BYTES) { "salt must be $SALT_BYTES bytes" }
        return DOMAIN_SLOT.encodeToByteArray() +
            vaultId +
            u16(slotIndex) +
            salt +
            u32(opsLimit) +
            u64(memLimit)
    }

    /** Spec §2.2, slot layout B: `"vault/bioslot/v1" || vault_id || u16(i)`. */
    fun biometricSlotAssociatedData(vaultId: ByteArray, slotIndex: Int): ByteArray {
        requireVaultId(vaultId)
        require(slotIndex in 0..0xFFFF) { "slot index out of range: $slotIndex" }
        return DOMAIN_BIOSLOT.encodeToByteArray() + vaultId + u16(slotIndex)
    }

    /**
     * Spec §5.1, the associated data for an item's wrapped content key:
     * `"vault/filekey/v1" || vault_id || item_id` for blobs, and
     * `"vault/thumbkey/v1" || vault_id || item_id` for thumbnails (§6.4).
     */
    fun contentKeyAssociatedData(kind: ItemKind, vaultId: ByteArray, itemId: ByteArray): ByteArray {
        requireVaultId(vaultId)
        requireItemId(itemId)
        val domain = when (kind) {
            ItemKind.BLOB -> DOMAIN_FILE_KEY
            ItemKind.THUMBNAIL -> DOMAIN_THUMB_KEY
        }
        return domain.encodeToByteArray() + vaultId + itemId
    }

    /**
     * Spec §5.2, the associated data for chunk `i`:
     * `domain || vault_id || item_id || u64(i) || u8(is_last) || u32(chunk_size)`,
     * where `domain` is `"vault/blob/v1"` or `"vault/thumb/v1"`.
     */
    fun chunkAssociatedData(
        kind: ItemKind,
        vaultId: ByteArray,
        itemId: ByteArray,
        chunkIndex: Long,
        isLast: Boolean,
        chunkSize: Int,
    ): ByteArray {
        requireVaultId(vaultId)
        requireItemId(itemId)
        require(chunkSize >= 0) { "chunk size must not be negative" }
        val domain = when (kind) {
            ItemKind.BLOB -> DOMAIN_BLOB_CHUNK
            ItemKind.THUMBNAIL -> DOMAIN_THUMB_CHUNK
        }
        return domain.encodeToByteArray() +
            vaultId +
            itemId +
            u64(chunkIndex) +
            byteArrayOf(if (isLast) 1 else 0) +
            u32(chunkSize.toLong())
    }

    /**
     * Spec §6.1:
     * `"vault/manifest/v1" || vault_id || u8(manifest_version) || u64(generation)`.
     * Binding `generation` means an old manifest cannot be relabelled as newer.
     */
    fun manifestAssociatedData(vaultId: ByteArray, manifestVersion: Int, generation: Long): ByteArray {
        requireVaultId(vaultId)
        require(manifestVersion in 0..0xFF) { "manifest_version is a u8" }
        return DOMAIN_MANIFEST.encodeToByteArray() + vaultId + byteArrayOf(manifestVersion.toByte()) + u64(generation)
    }

    /** Spec §7: `"vault/state/v1" || vault_id`, for the rollback anchor `vault.state`. */
    fun stateAssociatedData(vaultId: ByteArray): ByteArray {
        requireVaultId(vaultId)
        return DOMAIN_STATE.encodeToByteArray() + vaultId
    }

    /** Spec §5.2: `nonce_i = nonce_prefix(16) || u64(i)`, 24 bytes. */
    fun chunkNonce(noncePrefix: ByteArray, chunkIndex: Long): ByteArray {
        require(noncePrefix.size == NONCE_PREFIX_BYTES) {
            "nonce prefix must be $NONCE_PREFIX_BYTES bytes, was ${noncePrefix.size}"
        }
        return noncePrefix + u64(chunkIndex)
    }

    // ---- Little-endian encoders. Spec §0: every integer, no exceptions. ----

    fun u16(value: Int): ByteArray {
        require(value in 0..0xFFFF) { "u16 out of range: $value" }
        return byteArrayOf(value.toByte(), (value ushr 8).toByte())
    }

    fun u32(value: Long): ByteArray {
        require(value in 0..0xFFFF_FFFFL) { "u32 out of range: $value" }
        return ByteArray(4) { i -> (value ushr (8 * i)).toByte() }
    }

    fun u64(value: Long): ByteArray {
        require(value >= 0) { "u64 must not be negative: $value" }
        return ByteArray(8) { i -> (value ushr (8 * i)).toByte() }
    }

    /** Signed 64-bit, little-endian two's complement: the format's `i64` timestamps. */
    fun i64(value: Long): ByteArray = ByteArray(8) { i -> (value ushr (8 * i)).toByte() }

    /** Reads a little-endian u32 at [offset]. */
    fun readU32(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 3 downTo 0) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        return value
    }

    /**
     * Reads a little-endian u64 at [offset]. A value of 2⁶³ or more comes back
     * negative; callers treat that as out of range, since no length in this
     * format can be that large.
     */
    fun readU64(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 7 downTo 0) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        return value
    }

    // ---- Wipe and compare --------------------------------------------------

    /**
     * Overwrites [bytes] with zeroes.
     *
     * Both a Kotlin fill and `sodium_memzero`, deliberately. The fill is
     * guaranteed by the JVM; `sodium_memzero` is the one the compiler cannot
     * elide as a dead store. Belt and braces, because getting this wrong is
     * silent — and because the write-back behaviour of JNA's array marshalling
     * is what [VaultCryptoWipeTest] exists to check rather than assume.
     *
     * Read docs/VAULT_FORMAT.md §14 for what this cannot reach.
     */
    fun wipe(bytes: ByteArray) {
        bytes.fill(0)
        if (bytes.isNotEmpty()) {
            LibsodiumUtil.memzero(bytes.asUByteArray())
        }
    }

    /** `sodium_memcmp`. Spec §0 requires this for every hash, tag and key. */
    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        if (a.isEmpty()) return true
        return LibsodiumUtil.memcmp(a.asUByteArray(), b.asUByteArray())
    }

    // ---- Guards ------------------------------------------------------------

    private fun requireVaultId(vaultId: ByteArray) {
        require(vaultId.size == VAULT_ID_BYTES) {
            "vault_id must be $VAULT_ID_BYTES bytes, was ${vaultId.size}"
        }
    }

    private fun requireHwSecretInput(input: ByteArray) {
        require(input.size == HW_SECRET_INPUT_BYTES) {
            "the hardware secret input must be $HW_SECRET_INPUT_BYTES bytes, was ${input.size}"
        }
    }

    private fun requireItemId(itemId: ByteArray) {
        require(itemId.size == ITEM_ID_BYTES) {
            "item_id must be $ITEM_ID_BYTES bytes, was ${itemId.size}"
        }
    }

    private fun requireKeyAndNonce(key: SecretBytes, nonce: ByteArray) {
        require(key.size == KEY_BYTES) {
            "key must be $KEY_BYTES bytes, was ${key.size}"
        }
        require(nonce.size == NONCE_BYTES) {
            "nonce must be $NONCE_BYTES bytes, was ${nonce.size}"
        }
    }
}

/**
 * A sealed value did not open: tampering, truncation, the wrong key, or the
 * wrong associated data. Which of those it is cannot be known, and the format
 * treats them identically (spec §0).
 *
 * Carries no detail on purpose. There is nothing safe to put in the message —
 * every input to the failed operation is either key material or something that
 * would help an attacker distinguish cases.
 */
open class VaultTamperedException internal constructor(message: String) : Exception(message) {
    constructor() : this("A sealed value failed to open: wrong key, or the data was altered.")
}
