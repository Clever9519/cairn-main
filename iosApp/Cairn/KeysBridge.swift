import Foundation
import CairnKeys
import Shared // the shared module's iPhone framework, baseName "Shared" in shared/build.gradle.kts (P33.0b)

/*
 * P33.4: makes the CairnKeys package's two shims conform to the Kotlin interfaces `EnclaveShim` and `AesGcmShim`
 * (shared/src/iosLogic/kotlin/com/cairnlabs/core/crypto/IosKeyShims.kt). Written at P33.4, first compiled at P33.6.
 *
 * Kotlin/Native exports an interface as an Objective-C protocol named with the framework's prefix (`SharedEnclaveShim`,
 * `SharedAesGcmShim`) and gives Swift the plain name; `Shared.EnclaveShim` below names it through the module, so
 * nothing clashes with the package's own types. `ByteArray` is `KotlinByteArray` (`size`, `get(index:)`,
 * `set(index:value:)`, `Int8` bytes), `IntArray` is `KotlinIntArray`, Kotlin's `Int` is `Int32`.
 *
 * Kotlin owns the arrays it passes in and wipes them. The bridge copies them into byte arrays of its own, which it
 * wipes before returning, and writes results back into Kotlin's arrays. Nothing here throws: Kotlin's index errors
 * cannot cross into Swift, so every size is checked before any `get` or `set`.
 *
 * The one call site, in the app's start (AppDelegate.swift, P33.0b), before the first scene attaches:
 *     IosStartup.shared.launch(enclave: EnclaveShimBridge(), aes: AesGcmShimBridge())
 *
 * `nonisolated`: Kotlin calls these from the vault's worker thread, never the main actor, and the app target may make
 * the main actor its default.
 */

nonisolated final class EnclaveShimBridge: NSObject, Shared.EnclaveShim, Sendable {
    private let keys = EnclaveKeyAgreement()

    func isAvailable() -> Bool {
        keys.isAvailable()
    }

    func createKey(failureOut: KotlinIntArray) -> KotlinByteArray? {
        guard failureOut.size >= 2 else { return nil }
        var failure = KeyFailure()
        guard var wrapped = keys.createKey(failure: &failure) else {
            report(failure, into: failureOut)
            return nil
        }
        defer { KeyMemory.wipe(&wrapped) }
        let out = KotlinByteArray(size: Int32(wrapped.count))
        KotlinBytes.copy(wrapped, into: out)
        return out
    }

    func agree(wrappedKey: KotlinByteArray, candidates: KotlinByteArray, zOut: KotlinByteArray, failureOut: KotlinIntArray) -> Int32 {
        guard failureOut.size >= 2 else { return CairnKeys.EnclaveStatus.failed }
        var wrapped = KotlinBytes.bytes(of: wrappedKey)
        var all = KotlinBytes.bytes(of: candidates)
        var z = [UInt8](repeating: 0, count: Int(zOut.size))
        defer {
            KeyMemory.wipe(&wrapped)
            KeyMemory.wipe(&all)
            KeyMemory.wipe(&z)
        }
        var failure = KeyFailure()
        let j = keys.agree(wrappedKey: wrapped, candidates: all, zOut: &z, failure: &failure)
        if j >= 0 {
            KotlinBytes.copy(z, into: zOut) // Z exists: written, and success reported, whatever follows
        } else {
            report(failure, into: failureOut)
        }
        return j
    }

    private func report(_ failure: KeyFailure, into failureOut: KotlinIntArray) {
        failureOut.set(index: 0, value: failure.domain)
        failureOut.set(index: 1, value: failure.code)
    }
}

nonisolated final class AesGcmShimBridge: NSObject, Shared.AesGcmShim, Sendable {
    private let aes = AesGcmSeal()

    func seal(key: KotlinByteArray, plaintext: KotlinByteArray, associatedData: KotlinByteArray, ivOut: KotlinByteArray, sealedOut: KotlinByteArray) -> Int32 {
        var keyBytes = KotlinBytes.bytes(of: key)
        var plain = KotlinBytes.bytes(of: plaintext)
        let ad = KotlinBytes.bytes(of: associatedData)
        var iv = [UInt8](repeating: 0, count: Int(ivOut.size))
        var sealed = [UInt8](repeating: 0, count: Int(sealedOut.size))
        defer {
            KeyMemory.wipe(&keyBytes)
            KeyMemory.wipe(&plain)
        }
        let status = aes.seal(key: keyBytes, plaintext: plain, associatedData: ad, ivOut: &iv, sealedOut: &sealed)
        if status == CairnKeys.AesGcmStatus.ok {
            KotlinBytes.copy(iv, into: ivOut)
            KotlinBytes.copy(sealed, into: sealedOut)
        }
        return status
    }

    func open(key: KotlinByteArray, iv: KotlinByteArray, sealed: KotlinByteArray, associatedData: KotlinByteArray, plainOut: KotlinByteArray) -> Int32 {
        var keyBytes = KotlinBytes.bytes(of: key)
        let ivBytes = KotlinBytes.bytes(of: iv)
        let sealedBytes = KotlinBytes.bytes(of: sealed)
        let ad = KotlinBytes.bytes(of: associatedData)
        var plain = [UInt8](repeating: 0, count: Int(plainOut.size))
        defer {
            KeyMemory.wipe(&keyBytes)
            KeyMemory.wipe(&plain)
        }
        let status = aes.open(key: keyBytes, iv: ivBytes, sealed: sealedBytes, associatedData: ad, plainOut: &plain)
        if status == CairnKeys.AesGcmStatus.ok {
            KotlinBytes.copy(plain, into: plainOut)
        }
        return status
    }
}

/** Byte copies between Kotlin's arrays and Swift's. Every index is inside both arrays, so Kotlin never throws. */
private nonisolated enum KotlinBytes {
    /** A copy of a Kotlin array, owned by the caller, who wipes it. */
    static func bytes(of array: KotlinByteArray) -> [UInt8] {
        let count = Int(array.size)
        var out = [UInt8](repeating: 0, count: count)
        for index in 0..<count {
            out[index] = UInt8(bitPattern: array.get(index: Int32(index)))
        }
        return out
    }

    /** Writes [source] into the start of a Kotlin array; never past its end. */
    static func copy(_ source: [UInt8], into array: KotlinByteArray) {
        let count = min(source.count, Int(array.size))
        for index in 0..<count {
            array.set(index: Int32(index), value: Int8(bitPattern: source[index]))
        }
    }
}
