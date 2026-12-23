import CryptoKit
import Foundation
import XCTest
@testable import CairnKeys

/*
 * P33.4: the Face ID slot's AES-256-GCM (VAULT_FORMAT §25.3, layout B: IV 12, ciphertext and tag 48 + 16 = 64). Round
 * trip, every kind of tampering, a new nonce per seal, wrong sizes, and the layout read back by CryptoKit directly.
 */
final class AesGcmSealTests: XCTestCase {

    private let aes = AesGcmSeal()
    private let associatedData: [UInt8] = Array("slot 2 associated data".utf8)

    private func random(_ count: Int) -> [UInt8] {
        var generator = SystemRandomNumberGenerator()
        return (0..<count).map { _ in UInt8.random(in: 0...255, using: &generator) }
    }

    private func sealed(_ key: [UInt8], _ plaintext: [UInt8]) -> (iv: [UInt8], sealed: [UInt8]) {
        var iv = [UInt8](repeating: 0, count: 12)
        var sealed = [UInt8](repeating: 0, count: plaintext.count + 16)
        XCTAssertEqual(aes.seal(key: key, plaintext: plaintext, associatedData: associatedData, ivOut: &iv, sealedOut: &sealed), AesGcmStatus.ok)
        return (iv, sealed)
    }

    private func opened(_ key: [UInt8], _ iv: [UInt8], _ sealed: [UInt8], _ ad: [UInt8]? = nil) -> (Int32, [UInt8]) {
        var plain = [UInt8](repeating: 0, count: sealed.count - 16)
        let status = aes.open(key: key, iv: iv, sealed: sealed, associatedData: ad ?? associatedData, plainOut: &plain)
        return (status, plain)
    }

    func testRoundTrip() {
        let key = random(32)
        let plaintext = random(48)
        let box = sealed(key, plaintext)
        XCTAssertEqual(box.sealed.count, 64)
        XCTAssertNotEqual(box.iv, [UInt8](repeating: 0, count: 12))
        let (status, plain) = opened(key, box.iv, box.sealed)
        XCTAssertEqual(status, AesGcmStatus.ok)
        XCTAssertEqual(plain, plaintext)
    }

    func testLayoutIsIvThenCiphertextThenTag() throws {
        let key = random(32)
        let plaintext = random(48)
        let box = sealed(key, plaintext)
        let combined = try AES.GCM.SealedBox(combined: box.iv + box.sealed)
        let plain = try AES.GCM.open(combined, using: SymmetricKey(data: key), authenticating: associatedData)
        XCTAssertEqual([UInt8](plain), plaintext)
    }

    func testEachSealHasANewNonce() {
        let key = random(32)
        let plaintext = random(48)
        let first = sealed(key, plaintext)
        let second = sealed(key, plaintext)
        XCTAssertNotEqual(first.iv, second.iv)
        XCTAssertNotEqual(first.sealed, second.sealed)
    }

    func testTamperingOpensNothingAndLeavesThePlaintextUntouched() {
        let key = random(32)
        let box = sealed(key, random(48))
        let zeros = [UInt8](repeating: 0, count: 48)

        var ciphertext = box.sealed
        ciphertext[0] ^= 0x01
        var tag = box.sealed
        tag[63] ^= 0x80
        var iv = box.iv
        iv[11] ^= 0x01
        var otherKey = key
        otherKey[31] ^= 0x01

        for (name, attempt) in [
            ("ciphertext", opened(key, box.iv, ciphertext)),
            ("tag", opened(key, box.iv, tag)),
            ("iv", opened(key, iv, box.sealed)),
            ("key", opened(otherKey, box.iv, box.sealed)),
            ("associated data", opened(key, box.iv, box.sealed, Array("other".utf8))),
        ] {
            XCTAssertEqual(attempt.0, AesGcmStatus.authenticationFailed, name)
            XCTAssertEqual(attempt.1, zeros, name)
        }
    }

    func testWrongSizesAreRefused() {
        let key = random(32)
        var iv = [UInt8](repeating: 0, count: 12)
        var sealedOut = [UInt8](repeating: 0, count: 64)
        let plaintext = random(48)
        XCTAssertEqual(aes.seal(key: random(31), plaintext: plaintext, associatedData: [], ivOut: &iv, sealedOut: &sealedOut), AesGcmStatus.badArgument)
        var shortIv = [UInt8](repeating: 0, count: 11)
        XCTAssertEqual(aes.seal(key: key, plaintext: plaintext, associatedData: [], ivOut: &shortIv, sealedOut: &sealedOut), AesGcmStatus.badArgument)
        var shortOut = [UInt8](repeating: 0, count: 63)
        XCTAssertEqual(aes.seal(key: key, plaintext: plaintext, associatedData: [], ivOut: &iv, sealedOut: &shortOut), AesGcmStatus.badArgument)
        XCTAssertEqual(iv, [UInt8](repeating: 0, count: 12), "nothing written on a refusal")

        let box = sealed(key, plaintext)
        var plain = [UInt8](repeating: 0, count: 47)
        XCTAssertEqual(aes.open(key: key, iv: box.iv, sealed: box.sealed, associatedData: associatedData, plainOut: &plain), AesGcmStatus.badArgument)
        var fifteen = [UInt8]()
        XCTAssertEqual(aes.open(key: key, iv: box.iv, sealed: Array(box.sealed.prefix(15)), associatedData: associatedData, plainOut: &fifteen), AesGcmStatus.badArgument)
        var full = [UInt8](repeating: 0, count: 48)
        XCTAssertEqual(aes.open(key: key, iv: Array(box.iv.prefix(11)), sealed: box.sealed, associatedData: associatedData, plainOut: &full), AesGcmStatus.badArgument)
        XCTAssertEqual(aes.open(key: random(16), iv: box.iv, sealed: box.sealed, associatedData: associatedData, plainOut: &full), AesGcmStatus.badArgument)
        XCTAssertEqual(full, [UInt8](repeating: 0, count: 48))
    }
}
