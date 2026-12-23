import CryptoKit
import CryptoTokenKit
import Foundation
import LocalAuthentication

/*
 * The statuses the two shims return, the same numbers as Kotlin's `EnclaveCodes` and `AesGcmCodes`
 * (shared/src/iosLogic/kotlin/com/cairnlabs/core/crypto/IosKeyShims.kt). IosKeysSwiftSourceTest checks that every value
 * here equals its Kotlin twin. Nothing in this package throws to its caller: every failure is one of these.
 */

/** What `EnclaveKeyAgreement` reports. Kotlin: `EnclaveCodes` (renamed here so the app, which sees both, has no clash). */
public enum EnclaveStatus {
    /** `agree`'s answer for any failure. */
    public static let failed: Int32 = -1

    /** None of the 128 candidates is a valid point. Code 0. */
    public static let domainNoValidPoint: Int32 = 1

    /** `SecureEnclave.isAvailable` is false. Code 0. */
    public static let domainNoEnclave: Int32 = 2

    /** A `CryptoKitError` other than `.underlyingCoreCryptoError`; the code is its `NSError` code. */
    public static let domainCryptokit: Int32 = 3

    /** An error in `NSOSStatusErrorDomain`; the code is the `OSStatus`. */
    public static let domainOsstatus: Int32 = 4

    /** A buffer of the wrong size was passed. Code 0. */
    public static let domainBadArgument: Int32 = 5

    /** Any other error; the code is its `NSError` code, clamped to an `Int32`. */
    public static let domainOther: Int32 = 6

    /** `CryptoKitError.underlyingCoreCryptoError(error:)`; the code is that inner number. */
    public static let domainCorecrypto: Int32 = 7

    /** An error in `TKErrorDomain` (CryptoTokenKit, which serves the Secure Enclave key); the code is its `NSError` code. */
    public static let domainTokenkit: Int32 = 8

    /** An error in `LAErrorDomain` (LocalAuthentication); the code is its `NSError` code. */
    public static let domainLocalauth: Int32 = 9
}

/** What `AesGcmSeal` reports. Kotlin: `AesGcmCodes` (renamed here for the same reason). */
public enum AesGcmStatus {
    public static let ok: Int32 = 0

    /** The tag did not match. */
    public static let authenticationFailed: Int32 = -1

    /** A buffer of the wrong size was passed. */
    public static let badArgument: Int32 = -2

    /** Anything else. */
    public static let failed: Int32 = -3
}

/** Where an Enclave failure came from (`EnclaveStatus.domain…`) and that source's own number. Neither is secret. */
public struct KeyFailure: Sendable, Equatable {
    public var domain: Int32
    public var code: Int32

    public init(domain: Int32 = 0, code: Int32 = 0) {
        self.domain = domain
        self.code = code
    }

    static let badArgument = KeyFailure(domain: EnclaveStatus.domainBadArgument, code: 0)
    static let noValidPoint = KeyFailure(domain: EnclaveStatus.domainNoValidPoint, code: 0)
    static let noEnclave = KeyFailure(domain: EnclaveStatus.domainNoEnclave, code: 0)

    /**
     * Sorts any error into a domain and a number. Kotlin's `EnclaveFailures` decides what it means. A CryptoKit error
     * that carries a number of its own reports that number, not the bridged `NSError` code (which only says which case
     * it is). `CryptoKitError` has no other case with a payload.
     */
    static func from(_ error: any Error) -> KeyFailure {
        if let kit = error as? CryptoKitError {
            if case let .underlyingCoreCryptoError(error: inner) = kit {
                return KeyFailure(domain: EnclaveStatus.domainCorecrypto, code: inner)
            }
            return KeyFailure(domain: EnclaveStatus.domainCryptokit, code: Int32(clamping: (kit as NSError).code))
        }
        let ns = error as NSError
        let code = Int32(clamping: ns.code)
        switch ns.domain {
        case NSOSStatusErrorDomain: return KeyFailure(domain: EnclaveStatus.domainOsstatus, code: code)
        case TKErrorDomain: return KeyFailure(domain: EnclaveStatus.domainTokenkit, code: code)
        case LAErrorDomain: return KeyFailure(domain: EnclaveStatus.domainLocalauth, code: code)
        default: return KeyFailure(domain: EnclaveStatus.domainOther, code: code)
        }
    }
}

/**
 * Wipes buffers that held key material with `memset_s`, which the compiler may not remove. An array is wiped in place
 * only when nothing else shares its storage, so callers wipe the arrays they made themselves, not ones passed in.
 */
public enum KeyMemory {
    public static func wipe(_ buffer: UnsafeMutableRawBufferPointer) {
        guard let base = buffer.baseAddress, buffer.count > 0 else { return }
        _ = memset_s(base, buffer.count, 0, buffer.count)
    }

    public static func wipe(_ bytes: inout [UInt8]) {
        bytes.withUnsafeMutableBytes { wipe($0) }
    }

    public static func wipe(_ data: inout Data) {
        data.withUnsafeMutableBytes { wipe($0) }
    }
}
