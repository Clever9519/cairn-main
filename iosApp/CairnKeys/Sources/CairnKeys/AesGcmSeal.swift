import CryptoKit
import Foundation

/*
 * AES-256-GCM from CryptoKit, for the Face ID and Touch ID slot only (iPhone rule 1; VAULT_FORMAT §25.3, layout B:
 * IV 12 bytes, then ciphertext and a 16-byte tag). Kotlin's `AesGcmShim` through iosApp/Cairn/KeysBridge.swift.
 * Every method returns an `AesGcmStatus`; nothing throws to the caller. The inputs are the caller's to wipe; our own
 * copies of the plaintext are wiped here. CryptoKit's `SymmetricKey` keeps its own copy of the key, which we cannot
 * reach; it is dropped when each call returns.
 *
 * Stateless, so it may be called from any thread: Kotlin calls it from the vault's worker, never the main actor.
 */
public nonisolated final class AesGcmSeal: Sendable {

    static let keyBytes = 32
    static let ivBytes = 12
    static let tagBytes = 16

    public init() {}

    /**
     * Seals [plaintext] under [key] (32 bytes) and [associatedData] with **a new random 12-byte nonce**, written to
     * [ivOut] (12 bytes). The ciphertext then the tag go to [sealedOut] (`plaintext.count + 16` bytes).
     */
    public func seal(
        key: [UInt8],
        plaintext: [UInt8],
        associatedData: [UInt8],
        ivOut: inout [UInt8],
        sealedOut: inout [UInt8]
    ) -> Int32 {
        guard key.count == Self.keyBytes, ivOut.count == Self.ivBytes,
              sealedOut.count == plaintext.count + Self.tagBytes else {
            return AesGcmStatus.badArgument
        }
        do {
            let box = try AES.GCM.seal(
                plaintext,
                using: SymmetricKey(data: key),
                nonce: AES.GCM.Nonce(),
                authenticating: associatedData
            )
            let ciphertext = box.ciphertext
            let tag = box.tag
            guard ciphertext.count == plaintext.count, tag.count == Self.tagBytes else { return AesGcmStatus.failed }
            let nonceBytes = box.nonce.withUnsafeBytes { Array($0) }
            guard nonceBytes.count == Self.ivBytes else { return AesGcmStatus.failed }
            ivOut.replaceSubrange(0..<Self.ivBytes, with: nonceBytes)
            sealedOut.replaceSubrange(0..<ciphertext.count, with: ciphertext)
            sealedOut.replaceSubrange(ciphertext.count..<(ciphertext.count + Self.tagBytes), with: tag)
            return AesGcmStatus.ok
        } catch {
            return AesGcmStatus.failed
        }
    }

    /**
     * Opens [sealed] (ciphertext then 16-byte tag) under [key] (32 bytes), [iv] (12 bytes) and [associatedData]. The
     * plaintext goes to [plainOut] (`sealed.count - 16` bytes); on any failure [plainOut] is left untouched. A wrong
     * tag is `AesGcmStatus.authenticationFailed`.
     */
    public func open(
        key: [UInt8],
        iv: [UInt8],
        sealed: [UInt8],
        associatedData: [UInt8],
        plainOut: inout [UInt8]
    ) -> Int32 {
        guard key.count == Self.keyBytes, iv.count == Self.ivBytes, sealed.count >= Self.tagBytes,
              plainOut.count == sealed.count - Self.tagBytes else {
            return AesGcmStatus.badArgument
        }
        let split = sealed.count - Self.tagBytes
        do {
            let box = try AES.GCM.SealedBox(
                nonce: AES.GCM.Nonce(data: iv),
                ciphertext: Array(sealed[0..<split]),
                tag: Array(sealed[split...])
            )
            var plain = try AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: associatedData)
            defer { KeyMemory.wipe(&plain) }
            guard plain.count == plainOut.count else { return AesGcmStatus.failed }
            plain.withUnsafeBytes { source in
                plainOut.withUnsafeMutableBytes { out in out.copyMemory(from: source) }
            }
            return AesGcmStatus.ok
        } catch CryptoKitError.authenticationFailure {
            return AesGcmStatus.authenticationFailed
        } catch {
            return AesGcmStatus.failed
        }
    }
}
