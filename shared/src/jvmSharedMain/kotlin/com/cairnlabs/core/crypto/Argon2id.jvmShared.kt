package com.cairnlabs.core.crypto

import com.ionspin.kotlin.crypto.LibsodiumInitializer
import com.sun.jna.Function
import com.sun.jna.Library
import com.sun.jna.Native
import java.lang.reflect.Proxy

/**
 * `crypto_pwhash` with a `byte[]` password. See the expect declaration for why
 * this exists.
 *
 * ### Why it reaches through the bindings' own proxy
 *
 * The obvious approach — declare a second JNA interface and
 * `Native.load("sodium", ...)` — **does not work**, and finding that out cost a
 * test run worth keeping a note about. On the desktop JVM the bindings do not
 * load a library named `sodium` from the library path: goterl's
 * `SharedLibraryLoader` extracts a platform-specific file (on Windows,
 * `libdynamic-msvc-x86-64-libsodium.dll`) to a temporary directory and loads it
 * from there. A fresh `Native.load("sodium", ...)` then fails with
 * `UnsatisfiedLinkError: Native library (win32-x86-64/sodium.dll) not found`.
 *
 * Replicating goterl's platform switch here would mean hard-coding its file
 * names and depending on its internals, and it would be wrong on Android, where
 * the `.so` comes out of the APK instead.
 *
 * So this takes the [Function] off the `NativeLibrary` the bindings already
 * loaded, via the JNA proxy behind `LibsodiumInitializer.sodiumJna`. That gives
 * one loaded copy of libsodium for the whole process, the same one every other
 * call in this project goes through, with no second extraction and no path
 * guessing. The Android artifact exposes the identical `sodiumJna` proxy, which
 * is why one implementation serves both targets.
 *
 * The C signature being invoked:
 * ```c
 * int crypto_pwhash(unsigned char * const out, unsigned long long outlen,
 *                   const char * const passwd, unsigned long long passwdlen,
 *                   const unsigned char * const salt,
 *                   unsigned long long opslimit, size_t memlimit, int alg);
 * ```
 *
 * ### Argument widths, and the one place this differs from the bindings
 *
 * JNA picks each argument's native width from its Kotlin type: `Long` is always
 * 8 bytes and `Int` always 4. The `unsigned long long` arguments are 8 bytes on
 * every ABI, so they are always `Long`.
 *
 * **`memlimit` is a `size_t`, whose width depends on the ABI** — 4 bytes on
 * armeabi-v7a and x86, 8 on arm64-v8a and x86_64. The bindings declare it as
 * `long` everywhere, which is wrong on 32-bit: the 8 bytes pushed for it shift
 * every later argument, so libsodium reads `alg` from the high half of
 * `memlimit` (always 0 for a value under 4 GiB) and rejects the call. Every
 * Argon2id run would fail, calibration would read that as "cannot allocate",
 * and a 32-bit phone could never create a vault. So [pwhashArguments] passes
 * `memlimit` as `Int` when `Native.SIZE_T_SIZE` is 4 and as `Long` otherwise.
 * Everywhere else the bindings already declare `size_t` as `int`, which is
 * right on 32-bit and works on 64-bit; `crypto_pwhash` was the only exception.
 *
 * The bindings' own `String` `crypto_pwhash` is never called by this project,
 * so the bug they still carry does not reach us.
 *
 * The 64-bit path is byte-for-byte what it was, and the JVM tests cover it.
 * The 32-bit path is covered by a unit test of the argument list, **not by a
 * run on 32-bit hardware** — this machine is 64-bit with no emulator. P4.1's
 * instrumented test must run on a 32-bit ABI to close that.
 */
internal actual object Argon2id {

    private val cryptoPwhash: Function by lazy {
        check(LibsodiumInitializer.isInitialized()) {
            "VaultCrypto.initialize() must be called before any crypto is used"
        }
        val handler = Proxy.getInvocationHandler(LibsodiumInitializer.sodiumJna)
        val libraryHandler = handler as? Library.Handler
            ?: error(
                "LibsodiumInitializer.sodiumJna is not a JNA proxy " +
                    "(${handler::class.java.name}). The bindings changed how they " +
                    "load libsodium; see the class docs.",
            )
        libraryHandler.nativeLibrary.getFunction("crypto_pwhash")
    }

    actual fun derive(
        outLen: Int,
        password: ByteArray,
        salt: ByteArray,
        opsLimit: Long,
        memLimit: Long,
        algorithm: Int,
    ): ByteArray {
        val out = ByteArray(outLen)
        val result = cryptoPwhash.invokeInt(
            pwhashArguments(
                out = out,
                password = password,
                salt = salt,
                opsLimit = opsLimit,
                memLimit = memLimit,
                algorithm = algorithm,
                sizeTBytes = Native.SIZE_T_SIZE,
            ),
        )
        if (result != 0) {
            // No inputs in the message: the password is key material, and an
            // exception message is one of the places CLAUDE.md rule 2 forbids it
            // from reaching.
            VaultCrypto.wipe(out)
            throw IllegalStateException(
                "crypto_pwhash failed (returned $result). The usual cause is a " +
                    "memlimit the device could not allocate.",
            )
        }
        return out
    }

    /**
     * The argument list for `crypto_pwhash`, with `memlimit` sized to match
     * this ABI's `size_t`. See the class docs.
     *
     * [sizeTBytes] is a parameter rather than read from `Native.SIZE_T_SIZE`
     * here so that the 32-bit layout can be unit-tested on a 64-bit machine.
     */
    internal fun pwhashArguments(
        out: ByteArray,
        password: ByteArray,
        salt: ByteArray,
        opsLimit: Long,
        memLimit: Long,
        algorithm: Int,
        sizeTBytes: Int,
    ): Array<Any> {
        val nativeMemLimit: Any = when (sizeTBytes) {
            4 -> {
                // Unreachable through VaultCrypto, which caps memlimit at
                // 64 MiB, but a silent truncation here would pass libsodium a
                // different cost from the one in the header.
                require(memLimit in 0..Int.MAX_VALUE.toLong()) {
                    "memlimit $memLimit does not fit a 32-bit size_t"
                }
                memLimit.toInt()
            }
            8 -> memLimit
            else -> throw IllegalStateException("Unsupported size_t width: $sizeTBytes bytes")
        }
        return arrayOf(
            out,
            out.size.toLong(),
            password,
            password.size.toLong(),
            salt,
            opsLimit,
            nativeMemLimit,
            algorithm,
        )
    }
}
