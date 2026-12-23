import CryptoKit
import Foundation
import Security

/*
 * The Secure Enclave key agreement of VAULT_FORMAT §25.1 and §25.2 (P33.4 plan §2). Kotlin's `EnclaveShim` through
 * iosApp/Cairn/KeysBridge.swift. It never sees the PIN, the input or `hardware_secret`: only the 128 candidates in,
 * and `j` and `Z` out. It never reads the key's public half and never signs.
 *
 * Release and device builds use only the Secure Enclave. The ordinary software key exists only in a simulator DEBUG
 * build (and in the tests), inside `#if targetEnvironment(simulator) && DEBUG`; IosKeysSwiftSourceTest enforces it.
 *
 * Stateless, so it may be called from any thread: Kotlin calls it from the vault's worker, never the main actor.
 */

/** The one thing the agreement needs from a private key. Both CryptoKit key types already have this method. */
protocol KeyAgreeing {
    func sharedSecretFromKeyAgreement(with point: P256.KeyAgreement.PublicKey) throws -> SharedSecret
}

extension SecureEnclave.P256.KeyAgreement.PrivateKey: KeyAgreeing {}

#if targetEnvironment(simulator) && DEBUG
// The simulator has no Secure Enclave (§25.2: the simulator and the tests use an ordinary software key).
extension P256.KeyAgreement.PrivateKey: KeyAgreeing {}
#endif

public nonisolated final class EnclaveKeyAgreement: Sendable {

    /** How many candidates there are, and their size (§25.1). Kotlin: `VaultCrypto.HW_POINT_CANDIDATES`. */
    static let candidateCount = 128
    static let candidateBytes = 32
    static let candidatesBytes = candidateCount * candidateBytes
    static let zBytes = 32

    public init() {}

    /** Whether a key can be made here. A device without a Secure Enclave cannot keep a vault; there is no fallback. */
    public func isAvailable() -> Bool {
        #if targetEnvironment(simulator) && DEBUG
        return true
        #else
        return SecureEnclave.isAvailable
        #endif
    }

    /**
     * Makes a new key usable only while the phone is unlocked, only on this device, with no Face ID or passcode
     * (§25.2), and returns its wrapped form (`dataRepresentation`, useless off this phone's Enclave) for Kotlin to keep
     * in the Keychain. Its public key is never read. On failure returns nil and fills [failure].
     */
    public func createKey(failure: inout KeyFailure) -> [UInt8]? {
        #if targetEnvironment(simulator) && DEBUG
        let soft = P256.KeyAgreement.PrivateKey()
        var raw = soft.rawRepresentation
        defer { KeyMemory.wipe(&raw) }
        return [UInt8](raw)
        #else
        guard SecureEnclave.isAvailable else {
            failure = .noEnclave
            return nil
        }
        var accessError: Unmanaged<CFError>?
        guard let access = SecAccessControlCreateWithFlags(
            kCFAllocatorDefault,
            kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
            .privateKeyUsage,
            &accessError
        ) else {
            if let error = accessError?.takeRetainedValue() {
                failure = .from(error)
            } else {
                failure = KeyFailure(domain: EnclaveStatus.domainOther, code: 0)
            }
            return nil
        }
        do {
            let key = try SecureEnclave.P256.KeyAgreement.PrivateKey(accessControl: access)
            var wrapped = key.dataRepresentation
            defer { KeyMemory.wipe(&wrapped) }
            return [UInt8](wrapped)
        } catch {
            failure = .from(error)
            return nil
        }
        #endif
    }

    /**
     * One guess's Enclave call (§25.1): `j` and `Z` from the 128 candidates (`c_i` at `i * 32`) and the key that
     * [wrappedKey] names. Returns `j`, with `Z` in [zOut] (32 bytes); or `EnclaveStatus.failed` with [failure] filled
     * and [zOut] untouched. **Once `Z` exists it reports success.** The inputs are the caller's to wipe.
     */
    public func agree(wrappedKey: [UInt8], candidates: [UInt8], zOut: inout [UInt8], failure: inout KeyFailure) -> Int32 {
        guard !wrappedKey.isEmpty, candidates.count == Self.candidatesBytes, zOut.count == Self.zBytes else {
            failure = .badArgument
            return EnclaveStatus.failed
        }
        #if targetEnvironment(simulator) && DEBUG
        let key: P256.KeyAgreement.PrivateKey
        do {
            key = try P256.KeyAgreement.PrivateKey(rawRepresentation: wrappedKey)
        } catch {
            failure = .from(error)
            return EnclaveStatus.failed
        }
        #else
        var wrapped = Data(wrappedKey)
        defer { KeyMemory.wipe(&wrapped) }
        let key: SecureEnclave.P256.KeyAgreement.PrivateKey
        do {
            key = try SecureEnclave.P256.KeyAgreement.PrivateKey(dataRepresentation: wrapped)
        } catch {
            failure = .from(error)
            return EnclaveStatus.failed
        }
        #endif
        return Self.agree(candidates: candidates, key: key, zOut: &zOut, failure: &failure)
    }

    /**
     * The candidate scan and the one agreement, for any key (the tests pass a software key made from the vectors' `d`).
     *
     * **All 128 candidates are tried on every call, with no early exit**, and the first valid one is kept by a plain
     * assignment, so the number of tries does not show in the timing. `0x02 ‖ c_i` is built in one buffer of our own,
     * wiped at the end. CryptoKit checks the point (on the curve, `x` below the prime); the invalid ones' errors are
     * dropped. CryptoKit's own copies inside its point objects cannot be wiped; they are dropped when this returns.
     */
    static func agree<Key: KeyAgreeing>(
        candidates: [UInt8],
        key: Key,
        zOut: inout [UInt8],
        failure: inout KeyFailure
    ) -> Int32 {
        guard candidates.count == candidatesBytes, zOut.count == zBytes else {
            failure = .badArgument
            return EnclaveStatus.failed
        }
        let encoded = UnsafeMutableRawBufferPointer.allocate(byteCount: 1 + candidateBytes, alignment: 1)
        defer {
            KeyMemory.wipe(encoded)
            encoded.deallocate()
        }
        encoded.storeBytes(of: UInt8(0x02), toByteOffset: 0, as: UInt8.self)
        let body = UnsafeMutableRawBufferPointer(rebasing: encoded[1...])

        var j = EnclaveStatus.failed
        var chosen: P256.KeyAgreement.PublicKey?
        candidates.withUnsafeBytes { all in
            for i in 0..<candidateCount {
                body.copyMemory(from: UnsafeRawBufferPointer(rebasing: all[(i * candidateBytes)..<((i + 1) * candidateBytes)]))
                let point = try? P256.KeyAgreement.PublicKey(compressedRepresentation: UnsafeRawBufferPointer(encoded))
                let isFirst = point != nil && j < 0
                if isFirst {
                    j = Int32(i)
                    chosen = point
                }
            }
        }
        guard let point = chosen else {
            failure = .noValidPoint // chance about 2^-128; Kotlin reports it as temporary
            return EnclaveStatus.failed
        }

        let secret: SharedSecret
        do {
            secret = try key.sharedSecretFromKeyAgreement(with: point)
        } catch {
            failure = .from(error) // no Z: a locked phone, a key that is not this Enclave's, anything else
            return EnclaveStatus.failed
        }
        // Z exists: success from here, whatever happens (a P-256 shared secret is always 32 bytes).
        secret.withUnsafeBytes { z in
            zOut.withUnsafeMutableBytes { out in
                out.copyMemory(from: UnsafeRawBufferPointer(rebasing: z.prefix(zBytes)))
            }
        }
        return j
    }
}
