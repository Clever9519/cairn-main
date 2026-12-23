import CryptoKit
import CryptoTokenKit
import Foundation
import LocalAuthentication
import XCTest
@testable import CairnKeys

/*
 * P33.4 plan §3: testvectors/hw-secret-p256.json against CryptoKit on the simulator, with an ordinary software key made
 * from the vectors' fixed `d` (allowed in tests, §25.2). Checks what only CryptoKit can: every `c_i` before `j` is
 * refused as a compressed point, `c_j` is accepted, `Z` matches, and a point and its mirror give the same `Z`.
 * `hardware_secret` is not computed here: it is BLAKE2b in libsodium, tested by the Kotlin vector tests.
 *
 * The file is read from the repository through `#filePath`, not copied in as a resource: SwiftPM cannot take a resource
 * from outside the package folder, and a second copy could drift from the one Python checks. A simulator test runs as a
 * Mac process, so it can read the checkout.
 */
final class HwSecretVectorTests: XCTestCase {

    // MARK: - The vectors themselves

    func testEveryCandidateBeforeJIsRefusedAndCjIsAccepted() throws {
        let vectors = try Vectors.load()
        XCTAssertGreaterThanOrEqual(vectors.cases.count, 6)
        XCTAssertGreaterThanOrEqual(vectors.cases.filter { $0.j >= 4 }.count, 2)
        for item in vectors.cases {
            XCTAssertEqual(item.candidates.map(\.i), Array(0...item.j), "seed \(item.seed): every c_i up to j")
            for candidate in item.candidates {
                let encoded = try [UInt8(0x02)] + hex(candidate.c)
                let point = try? P256.KeyAgreement.PublicKey(compressedRepresentation: encoded)
                XCTAssertEqual(point != nil, candidate.valid, "seed \(item.seed), i \(candidate.i)")
                XCTAssertEqual(candidate.valid, candidate.i == item.j, "seed \(item.seed): only c_j is valid")
            }
            XCTAssertEqual(item.candidates.last?.c, item.cJ)
        }
    }

    func testZMatchesForEveryCase() throws {
        let vectors = try Vectors.load()
        let key = try vectors.softwareKey()
        for item in vectors.cases {
            let point = try P256.KeyAgreement.PublicKey(compressedRepresentation: [UInt8(0x02)] + hex(item.cJ))
            let secret = try key.sharedSecretFromKeyAgreement(with: point)
            XCTAssertEqual(secret.withUnsafeBytes { Array($0) }, try hex(item.z), "seed \(item.seed)")
        }
    }

    func testMirrorGivesTheSameZ() throws {
        let vectors = try Vectors.load()
        let key = try vectors.softwareKey()
        let even = try P256.KeyAgreement.PublicKey(compressedRepresentation: try hex(vectors.mirror.compressed02))
        let odd = try P256.KeyAgreement.PublicKey(compressedRepresentation: try hex(vectors.mirror.compressed03))
        let z = try hex(vectors.mirror.z)
        XCTAssertEqual(try key.sharedSecretFromKeyAgreement(with: even).withUnsafeBytes { Array($0) }, z)
        XCTAssertEqual(try key.sharedSecretFromKeyAgreement(with: odd).withUnsafeBytes { Array($0) }, z)
    }

    // MARK: - The shim's scan and agreement, with the software key

    /** Positions 0..j from the vectors, then copies of `c_j` (valid) up to 126, and `c_127`: the answer is still `j`. */
    func testAgreeFindsTheFirstValidCandidateAndZ() throws {
        let vectors = try Vectors.load()
        let key = SoftKey(key: try vectors.softwareKey())
        for item in vectors.cases {
            var all = [UInt8]()
            for candidate in item.candidates { all += try hex(candidate.c) }
            for _ in (item.j + 1)..<127 { all += try hex(item.cJ) }
            all += try hex(item.c127)
            XCTAssertEqual(all.count, 128 * 32)
            var z = [UInt8](repeating: 0, count: 32)
            var failure = KeyFailure(domain: 99, code: 99)
            let j = EnclaveKeyAgreement.agree(candidates: all, key: key, zOut: &z, failure: &failure)
            XCTAssertEqual(j, Int32(item.j), "seed \(item.seed)")
            XCTAssertEqual(z, try hex(item.z), "seed \(item.seed)")
            XCTAssertEqual(failure, KeyFailure(domain: 99, code: 99), "untouched on success")
        }
    }

    func testOnlyTheLastCandidateValidIsFound() throws {
        let vectors = try Vectors.load()
        let key = SoftKey(key: try vectors.softwareKey())
        let invalid = try vectors.anInvalidCandidate()
        let item = vectors.cases[0]
        var all = [UInt8]()
        for _ in 0..<127 { all += invalid }
        all += try hex(item.cJ)
        var z = [UInt8](repeating: 0, count: 32)
        var failure = KeyFailure()
        XCTAssertEqual(EnclaveKeyAgreement.agree(candidates: all, key: key, zOut: &z, failure: &failure), 127)
        XCTAssertEqual(z, try hex(item.z))
    }

    func testNoValidCandidateIsAFailureWithZUntouched() throws {
        let vectors = try Vectors.load()
        let key = SoftKey(key: try vectors.softwareKey())
        let invalid = try vectors.anInvalidCandidate()
        var all = [UInt8]()
        for _ in 0..<128 { all += invalid }
        var z = [UInt8](repeating: 0, count: 32)
        var failure = KeyFailure()
        XCTAssertEqual(EnclaveKeyAgreement.agree(candidates: all, key: key, zOut: &z, failure: &failure), EnclaveStatus.failed)
        XCTAssertEqual(failure, KeyFailure(domain: EnclaveStatus.domainNoValidPoint, code: 0))
        XCTAssertEqual(z, [UInt8](repeating: 0, count: 32))
    }

    func testWrongSizesAreRefusedWithZUntouched() throws {
        let key = SoftKey(key: P256.KeyAgreement.PrivateKey())
        for (candidates, zSize) in [(127 * 32, 32), (128 * 32 + 1, 32), (128 * 32, 31), (128 * 32, 33)] {
            var z = [UInt8](repeating: 0, count: zSize)
            var failure = KeyFailure()
            let all = [UInt8](repeating: 0, count: candidates)
            XCTAssertEqual(EnclaveKeyAgreement.agree(candidates: all, key: key, zOut: &z, failure: &failure), EnclaveStatus.failed)
            XCTAssertEqual(failure, KeyFailure(domain: EnclaveStatus.domainBadArgument, code: 0))
            XCTAssertEqual(z, [UInt8](repeating: 0, count: zSize))
        }
        var z = [UInt8](repeating: 0, count: 32)
        var failure = KeyFailure()
        let all = [UInt8](repeating: 0, count: 128 * 32)
        XCTAssertEqual(EnclaveKeyAgreement().agree(wrappedKey: [], candidates: all, zOut: &z, failure: &failure), EnclaveStatus.failed)
        XCTAssertEqual(failure.domain, EnclaveStatus.domainBadArgument)
    }

    func testErrorsAreSortedByWhereTheyCameFrom() {
        // A CryptoKit case with no number of its own: the bridged NSError code.
        for kit in [CryptoKitError.incorrectKeySize, .incorrectParameterSize, .authenticationFailure, .wrapFailure, .unwrapFailure, .invalidParameter] {
            let expected = KeyFailure(domain: EnclaveStatus.domainCryptokit, code: Int32(clamping: (kit as NSError).code))
            XCTAssertEqual(KeyFailure.from(kit), expected, "\(kit)")
        }
        // CoreCrypto's own number, not the case's NSError code.
        XCTAssertEqual(
            KeyFailure.from(CryptoKitError.underlyingCoreCryptoError(error: -7)),
            KeyFailure(domain: EnclaveStatus.domainCorecrypto, code: -7)
        )
        XCTAssertEqual(
            KeyFailure.from(CryptoKitError.underlyingCoreCryptoError(error: Int32.min)),
            KeyFailure(domain: EnclaveStatus.domainCorecrypto, code: Int32.min)
        )
        let os = NSError(domain: NSOSStatusErrorDomain, code: -25308)
        XCTAssertEqual(KeyFailure.from(os), KeyFailure(domain: EnclaveStatus.domainOsstatus, code: -25308))
        let token = NSError(domain: TKErrorDomain, code: -3)
        XCTAssertEqual(KeyFailure.from(token), KeyFailure(domain: EnclaveStatus.domainTokenkit, code: -3))
        let auth = NSError(domain: LAErrorDomain, code: -2)
        XCTAssertEqual(KeyFailure.from(auth), KeyFailure(domain: EnclaveStatus.domainLocalauth, code: -2))
        let other = NSError(domain: "elsewhere", code: Int(Int64(Int32.max) + 5))
        XCTAssertEqual(KeyFailure.from(other), KeyFailure(domain: EnclaveStatus.domainOther, code: Int32.max))
        let low = NSError(domain: TKErrorDomain, code: Int(Int64(Int32.min) - 5))
        XCTAssertEqual(KeyFailure.from(low), KeyFailure(domain: EnclaveStatus.domainTokenkit, code: Int32.min))
    }

    // MARK: - The public calls, which use the software key only in a simulator DEBUG build

    /** Without the DEBUG flag the tests below would be left out quietly; this makes that a failure instead. */
    func testTheSimulatorTestBuildHasDebug() {
        #if targetEnvironment(simulator) && !DEBUG
        XCTFail("no DEBUG flag: the simulator key path was neither compiled nor tested")
        #endif
    }

    #if targetEnvironment(simulator) && DEBUG
    func testSimulatorKeyMakesTheSameZTwiceAndADifferentOneForANewKey() throws {
        let vectors = try Vectors.load()
        let item = vectors.cases[1]
        var all = [UInt8]()
        for candidate in item.candidates { all += try hex(candidate.c) }
        for _ in (item.j + 1)..<128 { all += try hex(item.cJ) }
        let shim = EnclaveKeyAgreement()
        XCTAssertTrue(shim.isAvailable())
        var failure = KeyFailure()
        let first = try XCTUnwrap(shim.createKey(failure: &failure))
        let second = try XCTUnwrap(shim.createKey(failure: &failure))
        var z1 = [UInt8](repeating: 0, count: 32)
        var z2 = [UInt8](repeating: 0, count: 32)
        var z3 = [UInt8](repeating: 0, count: 32)
        XCTAssertEqual(shim.agree(wrappedKey: first, candidates: all, zOut: &z1, failure: &failure), Int32(item.j))
        XCTAssertEqual(shim.agree(wrappedKey: first, candidates: all, zOut: &z2, failure: &failure), Int32(item.j))
        XCTAssertEqual(shim.agree(wrappedKey: second, candidates: all, zOut: &z3, failure: &failure), Int32(item.j))
        XCTAssertEqual(z1, z2)
        XCTAssertNotEqual(z1, z3)
        XCTAssertNotEqual(z1, [UInt8](repeating: 0, count: 32))
    }

    func testAGarbledKeyIsAFailureWithZUntouched() throws {
        var z = [UInt8](repeating: 0, count: 32)
        var failure = KeyFailure()
        let all = [UInt8](repeating: 0, count: 128 * 32)
        let j = EnclaveKeyAgreement().agree(wrappedKey: [1, 2, 3, 4, 5], candidates: all, zOut: &z, failure: &failure)
        XCTAssertEqual(j, EnclaveStatus.failed)
        XCTAssertTrue([EnclaveStatus.domainCryptokit, EnclaveStatus.domainCorecrypto].contains(failure.domain), "\(failure)")
        XCTAssertEqual(z, [UInt8](repeating: 0, count: 32))
    }
    #endif
}

// MARK: - Helpers

/** A software key for the tests' own use; the package's simulator-only conformance is not relied on. */
private struct SoftKey: KeyAgreeing {
    let key: P256.KeyAgreement.PrivateKey

    func sharedSecretFromKeyAgreement(with point: P256.KeyAgreement.PublicKey) throws -> SharedSecret {
        try key.sharedSecretFromKeyAgreement(with: point)
    }
}

private struct Vectors: Decodable {
    let privateKeyD: String
    let candidateCount: Int
    let cases: [Case]
    let mirror: Mirror

    enum CodingKeys: String, CodingKey {
        case privateKeyD = "private_key_d"
        case candidateCount = "candidate_count"
        case cases
        case mirror
    }

    struct Case: Decodable {
        let seed: Int
        let j: Int
        let candidates: [Candidate]
        let c127: String
        let cJ: String
        let z: String

        enum CodingKeys: String, CodingKey {
            case seed, j, candidates, z
            case c127 = "c_127"
            case cJ = "c_j"
        }
    }

    struct Candidate: Decodable {
        let i: Int
        let c: String
        let valid: Bool
    }

    struct Mirror: Decodable {
        let compressed02: String
        let compressed03: String
        let z: String

        enum CodingKeys: String, CodingKey {
            case compressed02 = "compressed_02"
            case compressed03 = "compressed_03"
            case z
        }
    }

    static func load() throws -> Vectors {
        let root = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent() // CairnKeysTests
            .deletingLastPathComponent() // Tests
            .deletingLastPathComponent() // CairnKeys
            .deletingLastPathComponent() // iosApp
            .deletingLastPathComponent() // the repository
        let url = root.appendingPathComponent("testvectors/hw-secret-p256.json")
        let vectors = try JSONDecoder().decode(Vectors.self, from: Data(contentsOf: url))
        XCTAssertEqual(vectors.candidateCount, 128)
        return vectors
    }

    func softwareKey() throws -> P256.KeyAgreement.PrivateKey {
        try P256.KeyAgreement.PrivateKey(rawRepresentation: try hex(privateKeyD))
    }

    func anInvalidCandidate() throws -> [UInt8] {
        let found = cases.flatMap(\.candidates).first { !$0.valid }
        return try hex(try XCTUnwrap(found).c)
    }
}

private struct BadHex: Error {}

private func hex(_ text: String) throws -> [UInt8] {
    let digits = Array(text.utf8)
    guard digits.count % 2 == 0 else { throw BadHex() }
    var out = [UInt8]()
    out.reserveCapacity(digits.count / 2)
    var index = 0
    while index < digits.count {
        guard let high = nibble(digits[index]), let low = nibble(digits[index + 1]) else { throw BadHex() }
        out.append(high << 4 | low)
        index += 2
    }
    return out
}

private func nibble(_ digit: UInt8) -> UInt8? {
    switch digit {
    case UInt8(ascii: "0")...UInt8(ascii: "9"): return digit - UInt8(ascii: "0")
    case UInt8(ascii: "a")...UInt8(ascii: "f"): return digit - UInt8(ascii: "a") + 10
    case UInt8(ascii: "A")...UInt8(ascii: "F"): return digit - UInt8(ascii: "A") + 10
    default: return nil
    }
}
