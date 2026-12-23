package com.cairnlabs.core.crypto

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.4 plan §4 item 1: the iPhone's Swift key code, read as text (this PC cannot compile Swift). VAULT_FORMAT §25.1 and
 * §25.2, iPhone rules 1 and 2:
 * - in every Swift file under iosApp/ outside `Tests/`, away from `#if targetEnvironment(simulator) && DEBUG`, the only
 *   private key named is `SecureEnclave.P256.KeyAgreement.PrivateKey`, `P256.KeyAgreement` is only ever followed by
 *   `.PublicKey`, no CryptoKit type is renamed with `typealias`, and `rawRepresentation` never appears; the create path
 *   checks `SecureEnclave.isAvailable`;
 * - the public key is never read and nothing signs;
 * - one `sharedSecretFromKeyAgreement` call, after a candidate loop with no early exit;
 * - every buffer of our own is wiped with `memset_s`;
 * - the statuses equal Kotlin's [EnclaveCodes] and [AesGcmCodes];
 * - the Mac workflow starts only by hand.
 */
class IosKeysSwiftSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    /** Swift without its comments (`/* */` not nested, and `//` to the end of a line; no string here holds either). */
    private fun code(file: File): String {
        val noBlock = file.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private val packageDir = root.resolve("iosApp/CairnKeys")
    private val sourcesDir = packageDir.resolve("Sources/CairnKeys")
    private val bridgeFile = root.resolve("iosApp/Cairn/KeysBridge.swift")

    /** Every Swift file of the app's own code: the package's sources and the bridge, never its tests. */
    private val appFiles: Map<String, String> by lazy {
        val files = sourcesDir.walkTopDown().filter { it.isFile && it.extension == "swift" }.toList() + bridgeFile
        assertTrue(files.size >= 4, "the package's sources and the bridge: $files")
        files.associate { it.relativeTo(root).invariantSeparatorsPath to code(it) }
    }

    private val enclave by lazy { code(sourcesDir.resolve("EnclaveKeyAgreement.swift")) }
    private val status by lazy { code(sourcesDir.resolve("KeyStatus.swift")) }

    /**
     * The lines that are inside a `#if targetEnvironment(simulator) && DEBUG` branch (its `#else` and `#elseif` are not),
     * by index. Nested `#if`s are followed.
     */
    private fun simulatorDebugLines(text: String): Set<Int> {
        val stack = ArrayDeque<Boolean>()
        val inside = mutableSetOf<Int>()
        text.lines().forEachIndexed { index, raw ->
            val line = raw.trim()
            when {
                line.startsWith("#if ") -> stack.addLast(line == SIMULATOR_DEBUG)
                line.startsWith("#elseif") || line == "#else" -> {
                    assertTrue(stack.isNotEmpty(), "unbalanced #else at line ${index + 1}")
                    stack.removeLast()
                    stack.addLast(false)
                }
                line == "#endif" -> {
                    assertTrue(stack.isNotEmpty(), "unbalanced #endif at line ${index + 1}")
                    stack.removeLast()
                }
                stack.any { it } -> inside += index
            }
        }
        assertTrue(stack.isEmpty(), "an #if is never closed")
        return inside
    }

    /** Every Swift file under iosApp/, its tests and hidden folders (SwiftPM's `.build`) left out. */
    private val everyAppSwiftFile: Map<String, String> by lazy {
        val files = root.resolve("iosApp").walkTopDown()
            .onEnter { dir -> dir.name != "Tests" && !dir.name.startsWith(".") }
            .filter { it.isFile && it.extension == "swift" }
            .toList()
        val paths = files.map { it.relativeTo(root).invariantSeparatorsPath }
        assertTrue("iosApp/Cairn/KeysBridge.swift" in paths, "the bridge is walked: $paths")
        assertTrue("iosApp/CairnKeys/Sources/CairnKeys/EnclaveKeyAgreement.swift" in paths, "the package is walked: $paths")
        assertTrue(paths.none { "/Tests/" in it }, "no test file: $paths")
        files.associate { it.relativeTo(root).invariantSeparatorsPath to code(it) }
    }

    /**
     * What breaks the software-key rule in [text] (Swift without comments), away from the simulator DEBUG branch. The
     * rest is joined and every space around a `.` dropped first, so a name split over lines or spaced out is still one
     * name. Allowed: `SecureEnclave.P256.KeyAgreement.PrivateKey` and `P256.KeyAgreement.PublicKey`, nothing else.
     */
    private fun softwareKeyViolations(text: String): List<String> {
        val inside = simulatorDebugLines(text)
        val outside = text.lines().filterIndexed { index, _ -> index !in inside }.joinToString("\n")
        val dotted = outside.replace(Regex("""\s*\.\s*"""), ".")
        val joined = dotted.replace(Regex("""\s+"""), " ")
        val found = mutableListOf<String>()
        fun around(at: Int) = joined.substring(maxOf(0, at - 30), minOf(joined.length, at + 50))
        fun isNamePart(at: Int) = at >= 0 && joined[at].let { it.isLetterOrDigit() || it == '_' || it == '.' }
        for (m in Regex("""\bPrivateKey\b""").findAll(joined)) {
            // Must end the whole name SecureEnclave.P256.KeyAgreement.PrivateKey, with nothing joined on before it.
            val start = m.range.last + 1 - ENCLAVE_KEY.length
            val isEnclave = start >= 0 && joined.startsWith(ENCLAVE_KEY, start) && !isNamePart(start - 1)
            if (!isEnclave) found += "PrivateKey not the Enclave's: ${around(m.range.first)}"
        }
        for (m in Regex("""\bP256\.KeyAgreement\b""").findAll(joined)) {
            val after = joined.substring(m.range.last + 1)
            val enclave = m.range.first >= "SecureEnclave.".length &&
                joined.substring(m.range.first - "SecureEnclave.".length, m.range.first) == "SecureEnclave." &&
                Regex("""^\.PrivateKey\b""").containsMatchIn(after)
            if (!enclave && !Regex("""^\.PublicKey\b""").containsMatchIn(after)) {
                found += "P256.KeyAgreement not followed by .PublicKey: ${around(m.range.first)}"
            }
        }
        // On the text that still has its lines, so the right side ends with its line (or starts on the next one).
        for (m in Regex("""\btypealias\s+\w+(<[^>]*>)?\s*=\s*([^\n;{]*)""").findAll(dotted)) {
            if (CRYPTOKIT_NAMES.containsMatchIn(m.groupValues[2])) found += "typealias of a CryptoKit type: ${m.value}"
        }
        if (joined.contains("rawRepresentation")) found += "rawRepresentation: ${around(joined.indexOf("rawRepresentation"))}"
        return found
    }

    @Test
    fun theSoftwareKeyAndRawRepresentationOnlyInASimulatorDebugBuild() {
        for ((path, text) in everyAppSwiftFile) {
            assertEquals(emptyList(), softwareKeyViolations(text), path)
        }
        // The simulator path is where this test expects it: the conformance, the creation, its rawRepresentation and
        // its use at agreement, all inside the branch.
        val inside = simulatorDebugLines(enclave)
        val simulatorLines = enclave.lines().filterIndexed { index, _ -> index in inside }.joinToString("\n")
        assertTrue(simulatorLines.contains("extension P256.KeyAgreement.PrivateKey: KeyAgreeing {}"))
        assertTrue(simulatorLines.contains("P256.KeyAgreement.PrivateKey()"))
        assertTrue(simulatorLines.contains("soft.rawRepresentation"))
        assertTrue(simulatorLines.contains("P256.KeyAgreement.PrivateKey(rawRepresentation: wrappedKey)"))
        assertTrue(enclave.contains("SecureEnclave.P256.KeyAgreement.PrivateKey(accessControl: access)"))
        assertTrue(enclave.contains("SecureEnclave.P256.KeyAgreement.PrivateKey(dataRepresentation:"))
    }

    /** The checker itself, on samples: every way of naming the software key outside the branch is caught. */
    @Test
    fun theSoftwareKeyCheckSeesEveryForm() {
        val bad = mapOf(
            "plain" to "let k = P256.KeyAgreement.PrivateKey()",
            "module" to "let k = CryptoKit.P256.KeyAgreement.PrivateKey()",
            "split line" to "let k = P256.KeyAgreement\n    .PrivateKey()",
            "spaced" to "let k = P256 . KeyAgreement . PrivateKey()",
            "self" to "let t = P256.KeyAgreement.PrivateKey.self",
            "namespace self" to "let t = P256.KeyAgreement.self",
            "typealias of the key" to "typealias Soft = P256.KeyAgreement.PrivateKey",
            "typealias of the namespace" to "typealias KA = P256.KeyAgreement\nlet k = try KA.PrivateKey()",
            "typealias of the Enclave" to "typealias SE = SecureEnclave",
            "typealias of the public key" to "typealias Point = P256.KeyAgreement.PublicKey",
            "typealias split" to "typealias Soft =\n    P256\n    .KeyAgreement",
            "generic typealias" to "typealias Box<T> = CryptoKit.P256",
            "a key by another path" to "let t = type(of: x).PrivateKey.self",
            "raw" to "let r = key.rawRepresentation",
            "else branch" to "#if targetEnvironment(simulator) && DEBUG\nlet a = 1\n#else\nlet k = P256.KeyAgreement.PrivateKey()\n#endif",
            "other #if" to "#if DEBUG\nlet k = P256.KeyAgreement.PrivateKey()\n#endif",
            "after the branch" to "#if targetEnvironment(simulator) && DEBUG\nlet a = 1\n#endif\nlet r = k.rawRepresentation",
            "Enclave name then software" to "let k = SecureEnclave.P256.KeyAgreement.PrivateKey.self\nlet s = P256.KeyAgreement.PrivateKey()",
            "prefixed Enclave" to "let k = MySecureEnclave.P256.KeyAgreement.PrivateKey()",
        )
        for ((name, sample) in bad) assertTrue(softwareKeyViolations(sample).isNotEmpty(), "missed: $name")

        val good = mapOf(
            "the Enclave key" to "let k = try SecureEnclave.P256.KeyAgreement.PrivateKey(dataRepresentation: d)",
            "the Enclave key split" to "let k = try SecureEnclave.P256.KeyAgreement\n    .PrivateKey(accessControl: a)",
            "a public key" to "let p = try? P256.KeyAgreement.PublicKey(compressedRepresentation: b)",
            "inside the branch" to "#if targetEnvironment(simulator) && DEBUG\nlet k = P256.KeyAgreement.PrivateKey()\nvar r = k.rawRepresentation\n#endif",
            "nested inside the branch" to "#if targetEnvironment(simulator) && DEBUG\n#if true\nlet k = P256.KeyAgreement.PrivateKey()\n#endif\n#endif",
            "an unrelated typealias" to "typealias Handler = (Int) -> Void",
        )
        for ((name, sample) in good) assertEquals(emptyList(), softwareKeyViolations(sample), name)
    }

    @Test
    fun theKeyIsMadeOnlyWhenTheEnclaveIsThere() {
        val create = enclave.substringAfter("public func createKey(").substringBefore("public func agree(")
        val device = create.substringAfter("#else").substringBefore("#endif")
        val check = device.indexOf("guard SecureEnclave.isAvailable else")
        assertTrue(check >= 0, "the device path checks SecureEnclave.isAvailable")
        assertTrue(check < device.indexOf("SecureEnclave.P256.KeyAgreement.PrivateKey(accessControl:"), "before any key is made")
        assertTrue(device.contains("failure = .noEnclave"))
        // Unlocked, this device only, no Face ID or passcode (§25.2).
        assertTrue(device.contains("kSecAttrAccessibleWhenUnlockedThisDeviceOnly"))
        assertTrue(device.contains(".privateKeyUsage,"))
        for (flag in listOf("userPresence", "biometry", "devicePasscode", "applicationPassword", ".or", ".and")) {
            assertFalse(device.contains(flag), "no $flag on the Enclave key")
        }
        val available = enclave.substringAfter("public func isAvailable()").substringBefore("public func createKey(")
        assertTrue(available.substringAfter("#else").substringBefore("#endif").contains("return SecureEnclave.isAvailable"))
    }

    @Test
    fun thePublicKeyIsNeverReadAndNothingSigns() {
        for ((path, text) in appFiles) {
            assertFalse(text.contains("publicKey"), "$path reads a public key")
            assertFalse(text.contains("Signing"), "$path signs")
            assertFalse(text.contains("x963Representation"), "$path exports a key")
            assertFalse(text.contains("derRepresentation") || text.contains("pemRepresentation"), "$path exports a key")
        }
    }

    @Test
    fun oneAgreementAfterACandidateLoopWithNoEarlyExit() {
        val all = appFiles.values.joinToString("\n")
        assertEquals(1, Regex("""\.sharedSecretFromKeyAgreement\(""").findAll(all).count(), "one agreement call")
        assertEquals(1, Regex("""func sharedSecretFromKeyAgreement\(""").findAll(all).count(), "the protocol's one declaration")

        val scan = enclave.substringAfter("static func agree<")
        val loopStart = scan.indexOf("for i in 0..<candidateCount {")
        assertTrue(loopStart >= 0, "the candidate loop")
        assertEquals(1, Regex("""\bfor\b""").findAll(scan).count(), "one loop")
        val loopOpen = scan.indexOf('{', loopStart)
        val loop = braced(scan, loopOpen)
        for (word in listOf("break", "return", "continue", "throw", "guard", "where")) {
            assertFalse(Regex("""\b$word\b""").containsMatchIn(loop), "no $word inside the candidate loop")
        }
        assertTrue(loop.contains("try? P256.KeyAgreement.PublicKey(compressedRepresentation:"))
        assertTrue(loop.contains("let isFirst = point != nil && j < 0"))
        val agreement = scan.indexOf(".sharedSecretFromKeyAgreement(")
        assertTrue(agreement > loopOpen + loop.length + 1, "the agreement comes after the whole loop")
        // Every candidate is checked by CryptoKit with the 0x02 sign byte (§25.1).
        assertTrue(scan.contains("storeBytes(of: UInt8(0x02), toByteOffset: 0"))
    }

    @Test
    fun everyBufferOfOurOwnIsWiped() {
        assertTrue(status.contains("memset_s(base, buffer.count, 0, buffer.count)"))
        val scan = enclave.substringAfter("static func agree<")
        assertTrue(scan.contains("KeyMemory.wipe(encoded)"))
        assertTrue(scan.contains("encoded.deallocate()"))
        val agree = enclave.substringAfter("public func agree(").substringBefore("static func agree<")
        assertTrue(agree.contains("defer { KeyMemory.wipe(&wrapped) }"))
        val create = enclave.substringAfter("public func createKey(").substringBefore("public func agree(")
        assertEquals(2, Regex("""defer \{ KeyMemory\.wipe\(&(raw|wrapped)\) }""").findAll(create).count())
        val bridge = code(bridgeFile)
        for (name in listOf("wrapped", "all", "z", "keyBytes", "plain")) {
            assertTrue(bridge.contains("KeyMemory.wipe(&$name)"), "the bridge wipes $name")
        }
        // No Data over memory that might not outlive it: the scan hands CryptoKit its own buffer directly.
        for ((path, text) in appFiles) assertFalse(text.contains("bytesNoCopy"), "$path")
    }

    @Test
    fun theStatusesEqualKotlins() {
        val kotlin = code(root.resolve("shared/src/iosLogic/kotlin/com/cairnlabs/core/crypto/IosKeyShims.kt"))
        for ((kotlinObject, swiftEnum) in listOf("EnclaveCodes" to "EnclaveStatus", "AesGcmCodes" to "AesGcmStatus")) {
            val kotlinValues = Regex("""const val (\w+) = (-?\d+)""")
                .findAll(braced(kotlin, kotlin.indexOf('{', kotlin.indexOf("object $kotlinObject"))))
                .associate { camel(it.groupValues[1]) to it.groupValues[2].toInt() }
            val swiftValues = Regex("""public static let (\w+): Int32 = (-?\d+)""")
                .findAll(braced(status, status.indexOf('{', status.indexOf("public enum $swiftEnum"))))
                .associate { it.groupValues[1] to it.groupValues[2].toInt() }
            assertTrue(kotlinValues.isNotEmpty())
            assertEquals(kotlinValues, swiftValues, "$swiftEnum matches $kotlinObject")
        }
        // Every domain Kotlin knows is one KeyFailure.from can report, and each comes from where its name says.
        val from = status.substringAfter("static func from(").substringBefore("public enum KeyMemory")
        assertTrue(from.contains("if case let .underlyingCoreCryptoError(error: inner) = kit {"))
        assertTrue(from.contains("KeyFailure(domain: EnclaveStatus.domainCorecrypto, code: inner)"))
        assertTrue(from.indexOf("as? CryptoKitError") in 0 until from.indexOf("let ns = error as NSError"), "CryptoKit first")
        for ((domain, name) in listOf("NSOSStatusErrorDomain" to "domainOsstatus", "TKErrorDomain" to "domainTokenkit", "LAErrorDomain" to "domainLocalauth")) {
            assertTrue(from.contains("case $domain: return KeyFailure(domain: EnclaveStatus.$name, code: code)"), domain)
        }
        assertTrue(from.contains("default: return KeyFailure(domain: EnclaveStatus.domainOther, code: code)"))
    }

    @Test
    fun theBridgeImplementsBothInterfacesAwayFromTheMainActor() {
        val bridge = code(bridgeFile)
        assertTrue(bridge.contains("nonisolated final class EnclaveShimBridge: NSObject, Shared.EnclaveShim, Sendable"))
        assertTrue(bridge.contains("nonisolated final class AesGcmShimBridge: NSObject, Shared.AesGcmShim, Sendable"))
        for (signature in listOf(
            "func isAvailable() -> Bool",
            "func createKey(failureOut: KotlinIntArray) -> KotlinByteArray?",
            "func agree(wrappedKey: KotlinByteArray, candidates: KotlinByteArray, zOut: KotlinByteArray, failureOut: KotlinIntArray) -> Int32",
            "func seal(key: KotlinByteArray, plaintext: KotlinByteArray, associatedData: KotlinByteArray, ivOut: KotlinByteArray, sealedOut: KotlinByteArray) -> Int32",
            "func open(key: KotlinByteArray, iv: KotlinByteArray, sealed: KotlinByteArray, associatedData: KotlinByteArray, plainOut: KotlinByteArray) -> Int32",
        )) assertTrue(bridge.contains(signature), signature)
        assertTrue(root.resolve("iosApp/Cairn/KeysBridge.swift").readText()
            .contains("IosStartup.shared.launch(enclave: EnclaveShimBridge(), aes: AesGcmShimBridge())"))
        for (shim in listOf(enclave, code(sourcesDir.resolve("AesGcmSeal.swift")))) {
            assertTrue(Regex("""public nonisolated final class \w+: Sendable \{""").containsMatchIn(shim))
        }
    }

    @Test
    fun theCodemagicWorkflowStartsOnlyByHandAndUsesNoSecrets() {
        val text = root.resolve("codemagic.yaml").readText()
        // No `triggering` section means Codemagic never starts it on a push, tag or pull request.
        assertFalse(Regex("""(?m)^\s*triggering\s*:""").containsMatchIn(text), "no automatic trigger")
        for (word in listOf("groups:", "vars:", "ios_signing", "android_signing", "publishing:", "app_store_connect")) {
            assertFalse(text.contains(word), "no secrets, signing or publishing: $word")
        }
        assertTrue(text.contains("instance_type: mac_mini_m2"))
        assertTrue(text.contains("python3 -I tools/hwvectors/make_hw_secret_p256.py --check"))
        assertTrue(text.contains("xcodebuild test -scheme CairnKeys"))
        assertTrue(text.contains("./gradlew :shared:iosSimulatorArm64Test"))
        assertTrue(text.contains("""[ "${'$'}SWIFT_TESTS" = passed ] && [ "${'$'}SHARED_TESTS" = passed ]"""))
    }

    @Test
    fun theMacWorkflowStartsOnlyByHand() {
        val workflow = root.resolve(".github/workflows/ios-keys.yml").readLines()
        val on = workflow.indexOfFirst { it.startsWith("on:") }
        assertTrue(on >= 0)
        assertEquals("on:", workflow[on].trim(), "no inline trigger list")
        val triggers = workflow.drop(on + 1).takeWhile { it.isBlank() || it.startsWith(" ") }
            .filter { it.isNotBlank() && !it.trim().startsWith("#") }
        assertEquals(listOf("workflow_dispatch:"), triggers.map { it.trim() })
        assertEquals(1, workflow.count { it.startsWith("on:") })
        val text = workflow.joinToString("\n")
        assertTrue(text.contains("python3 -I tools/hwvectors/make_hw_secret_p256.py --check"))
        assertTrue(text.contains("xcodebuild test -scheme CairnKeys"))
        assertTrue(text.contains("./gradlew :shared:iosSimulatorArm64Test"))
        assertFalse(text.contains("secrets."), "the workflow needs no secret")
        // A Keychain test that could not reach the Keychain is reported on the run, not passed silently.
        val marker = "KEYCHAIN-UNAVAILABLE-IN-TEST"
        val keychainTest = root.resolve("shared/src/iosTest/kotlin/com/cairnlabs/core/crypto/IosKeychainTest.kt").readText()
        assertTrue(keychainTest.contains("const val UNAVAILABLE_MARKER = \"$marker\""))
        assertTrue(keychainTest.contains("println(\"\$UNAVAILABLE_MARKER "))
        val report = text.substringAfter("- name: Report a Keychain check that could not run").substringBefore("- name: Upload test reports")
        assertTrue(report.contains("if: always()"))
        assertTrue(report.contains("grep -rqs \"$marker\" shared/build/test-results/"))
        assertTrue(report.contains("::warning "))
        assertTrue(report.contains(">> \"\$GITHUB_STEP_SUMMARY\""))
        assertFalse(report.contains("exit 1"), "the report never fails the run")
    }

    /** The text inside the braces that open at [open], without them. */
    private fun braced(text: String, open: Int): String {
        assertTrue(open >= 0 && text[open] == '{')
        var depth = 0
        for (index in open until text.length) {
            when (text[index]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return text.substring(open + 1, index)
            }
        }
        error("unbalanced braces")
    }

    /** `DOMAIN_NO_VALID_POINT` to `domainNoValidPoint`. */
    private fun camel(name: String): String = name.lowercase().split('_')
        .mapIndexed { index, part -> if (index == 0) part else part.replaceFirstChar { it.uppercase() } }
        .joinToString("")

    private companion object {
        const val SIMULATOR_DEBUG = "#if targetEnvironment(simulator) && DEBUG"
        const val ENCLAVE_KEY = "SecureEnclave.P256.KeyAgreement.PrivateKey"

        /** Names that mean a CryptoKit type on the right of a `typealias`. */
        val CRYPTOKIT_NAMES = Regex("""\b(CryptoKit|P256|P384|P521|Curve25519|SecureEnclave|KeyAgreement|PrivateKey|PublicKey|SymmetricKey|SharedSecret|AES|ChaChaPoly|HKDF|HMAC|SHA256|SHA384|SHA512|Insecure)\b""")
    }
}
