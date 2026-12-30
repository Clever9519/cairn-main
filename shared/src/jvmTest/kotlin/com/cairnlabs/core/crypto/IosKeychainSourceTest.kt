package com.cairnlabs.core.crypto

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P33.4 plan §4 item 2: the iPhone's Keychain code, read as text (the Security framework cannot run on a PC). CLAUDE.md,
 * rule 2 on iPhone: every item "this device only", never synchronised; the Face ID item released only by a face or
 * finger enrolled now, with no passcode fallback. `IosKeychainTest` (iosTest, simulator) runs the calls themselves.
 */
class IosKeychainSourceTest {

    private val root: File = File(System.getProperty("vault.testvectors") ?: error("vault.testvectors not set")).parentFile

    private fun code(path: String): String {
        val noBlock = root.resolve(path).readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        return noBlock.lines().joinToString("\n") { it.replace(Regex("//.*$"), "") }
    }

    private val keychain = code("shared/src/iosMain/kotlin/com/cairnlabs/core/crypto/IosKeychain.kt")
    private val faceId = code("shared/src/iosMain/kotlin/com/cairnlabs/core/unlock/IosFaceId.kt")

    private fun body(text: String, start: String, end: String): String {
        assertTrue(text.contains(start), "missing: $start")
        return text.substringAfter(start).substringBefore(end)
    }

    private val read get() = body(keychain, "override fun read(", "override fun write(")
    private val write get() = body(keychain, "override fun write(", "override fun probe(")
    private val probe get() = body(keychain, "override fun probe(", "override fun delete(")
    private val delete get() = body(keychain, "override fun delete(", "override fun deleteAll(")
    private val deleteAll get() = body(keychain, "override fun deleteAll(", "private fun itemQuery(")
    private val itemQuery get() = body(keychain, "private fun itemQuery(", "private fun newDictionary(")

    @Test
    fun everyAccessibilityIsThisDeviceOnly() {
        val used = Regex("""kSecAttrAccessible\w*""").findAll(keychain).map { it.value }.toSet()
        assertEquals(
            // Build 22: AfterFirstUnlock for Google Drive's renewal key alone, still this device only.
            setOf(
                "kSecAttrAccessible", "kSecAttrAccessibleWhenUnlockedThisDeviceOnly", "kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly",
                "kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly",
            ),
            used,
            "no other accessibility value appears",
        )
        assertTrue(write.contains("CFDictionaryAddValue(query, kSecAttrAccessible, kSecAttrAccessibleWhenUnlockedThisDeviceOnly)"))
        assertTrue(write.contains("KeychainCodes.PROTECTION_AFTER_FIRST_UNLOCK ->\n                    CFDictionaryAddValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)"))
    }

    @Test
    fun everyItemIsNeverSynchronised() {
        // The one query every call on an account starts from.
        assertTrue(itemQuery.contains("CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)"))
        assertTrue(itemQuery.contains("CFDictionaryAddValue(query, kSecAttrService, service)"))
        assertTrue(itemQuery.contains("CFDictionaryAddValue(query, kSecAttrAccount, name)"))
        assertTrue(itemQuery.contains("CFDictionaryAddValue(query, kSecAttrSynchronizable, kCFBooleanFalse)"))
        for ((name, fn) in listOf("read" to read, "write" to write, "probe" to probe, "delete" to delete)) {
            assertTrue(fn.contains("itemQuery(cf, account)"), "$name starts from itemQuery")
        }
        // Every value given to kSecAttrSynchronizable: false, or "any" only to delete everything.
        val values = Regex("""kSecAttrSynchronizable\s*,\s*(\w+)""").findAll(keychain).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("kCFBooleanFalse", "kSecAttrSynchronizableAny"), values)
        assertTrue(deleteAll.contains("kSecAttrSynchronizable, kSecAttrSynchronizableAny"))
        assertEquals(1, Regex("""kSecAttrSynchronizable\s*,\s*kSecAttrSynchronizableAny""").findAll(keychain).count(), "\"any\" only in deleteAll")
        assertFalse(keychain.contains("kSecAttrSynchronizable, kCFBooleanTrue"))
    }

    @Test
    fun onlyWriteAddsAndEveryAddUsesTheSameQuery() {
        val adds = Regex("""SecItemAdd\(""").findAll(keychain).count()
        val addsInWrite = Regex("""SecItemAdd\(query, null\)""").findAll(write).count()
        assertEquals(2, adds, "the add, and the add again after a duplicate was deleted")
        assertEquals(adds, addsInWrite, "SecItemAdd only in write, on itemQuery's query")
        assertFalse(keychain.contains("SecItemUpdate"), "a replace is delete then add, so the new protection holds")
    }

    @Test
    fun theFaceIdItemNeedsAFaceEnrolledNowAndNoPasscode() {
        val flags = Regex("""kSecAccessControl\w+""").findAll(keychain).map { it.value }.toSet()
        assertEquals(setOf("kSecAccessControlBiometryCurrentSet"), flags)
        val faceIdBranch = body(write, "KeychainCodes.PROTECTION_FACE_ID -> {", "var status = SecItemAdd")
        assertTrue(faceIdBranch.contains("kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly"))
        assertTrue(faceIdBranch.contains("kSecAccessControlBiometryCurrentSet"))
        assertTrue(faceIdBranch.contains("CFDictionaryAddValue(query, kSecAttrAccessControl, access)"))
        assertFalse(faceIdBranch.contains("kSecAttrAccessible,"), "access control carries the accessibility; both at once is refused")
        for (bad in listOf("DevicePasscode", "UserPresence", "BiometryAny", "ApplicationPassword", "kSecAccessControlOr")) {
            assertFalse(keychain.contains(bad), "no $bad")
            assertFalse(faceId.contains(bad), "no $bad")
        }
        // The prompt is biometrics only: the passcode policy never appears in IosFaceId.
        assertFalse(Regex("""LAPolicyDeviceOwnerAuthentication\b(?!WithBiometrics)""").containsMatchIn(faceId))
        assertTrue(faceId.contains("evaluatePolicy(LAPolicyDeviceOwnerAuthenticationWithBiometrics"))
    }

    @Test
    fun deleteAllCoversEveryClass() {
        for (c in listOf("kSecClassGenericPassword", "kSecClassInternetPassword", "kSecClassCertificate", "kSecClassKey", "kSecClassIdentity")) {
            assertTrue(deleteAll.contains(c), "deleteAll covers $c")
        }
        assertTrue(deleteAll.contains("SecItemDelete(query)"))
        assertFalse(deleteAll.contains("kSecAttrService"), "every item of the app, not only ours under the service")
    }

    @Test
    fun probeNeverPromptsAndReadUsesTheGivenContext() {
        assertTrue(probe.contains("LAContext().apply { interactionNotAllowed = true }"))
        assertTrue(probe.contains("kSecUseAuthenticationContext"))
        assertFalse(probe.contains("kSecReturn"), "the probe asks for no data")
        assertTrue(probe.contains("context.invalidate()"))
        assertTrue(read.contains("is LAContext -> authContext"))
        assertTrue(read.contains("CFDictionaryAddValue(query, kSecUseAuthenticationContext, bridged)"))
        // Deprecated, and not needed with an LAContext.
        for (old in listOf("kSecUseAuthenticationUI", "kSecUseOperationPrompt", "kSecUseNoAuthenticationUI")) assertFalse(keychain.contains(old))
    }

    @Test
    fun nativeCopiesAreWipedAndReleased() {
        // A value read: copied out once from the CFData iOS returned, which is immutable and never written into.
        assertTrue(read.contains("copyOut(found.reinterpret())"))
        val copy = body(keychain, "private fun copyOut(", "private fun wipe(")
        assertEquals(1, Regex("""\.readBytes\(length\)""").findAll(copy).count(), "read once")
        for (writer in listOf("memset", "memcpy", "memmove", "bzero", "CFDataGetMutableBytePtr", "CFDataReplaceBytes", "CFDataSetLength", "CFDataDeleteBytes", "CFDataAppendBytes")) {
            assertFalse(copy.contains(writer), "nothing writes into the CFData iOS returned: $writer")
            assertFalse(read.contains(writer), "read writes into no CFData: $writer")
        }
        assertFalse(keychain.contains("copyOutAndWipe"))
        // Only our own mutable CFData is wiped, and only in write, before release.
        val wipe = body(keychain, "private fun wipe(data: CFMutableDataRef)", "private fun failed(")
        assertTrue(wipe.contains("CFDataGetMutableBytePtr(data)"))
        assertTrue(wipe.contains("memset(bytes, 0, length.convert())"))
        assertFalse(keychain.contains("memset_s"), "memset_s may not be declared to cinterop")
        assertEquals(1, Regex("""\bmemset\(""").findAll(keychain).count(), "the one wipe")
        assertTrue(write.contains("data = CFDataCreateMutable("), "the written value's CFData is our own, mutable")
        val finally = write.substringAfter("finally {")
        assertTrue(finally.indexOf("wipe(it)") in 0 until finally.indexOf("CFRelease(it)"), "the written value is wiped before release")
        assertEquals(1, Regex("""\bwipe\(""").findAll(keychain.replace("fun wipe(", "")).count(), "wipe is called only in write")
        for ((name, fn) in listOf("read" to read, "write" to write, "probe" to probe, "delete" to delete, "deleteAll" to deleteAll)) {
            assertTrue(fn.contains("cf.releaseAll()"), "$name releases what it made")
        }
    }

    @Test
    fun nothingIsLoggedAndOnlyIosKeychainCallsTheKeychain() {
        for ((name, text) in listOf("IosKeychain" to keychain, "IosFaceId" to faceId)) {
            for (log in listOf("println", "NSLog", "print(", "Logger")) assertFalse(text.contains(log), "$name: no $log")
        }
        val dirs = listOf("shared/src/iosMain/kotlin", "shared/src/iosLogic/kotlin").map { root.resolve(it) }
        val callers = dirs.flatMap { dir -> dir.walk().filter { it.isFile && it.extension == "kt" }.toList() }
            .filter { Regex("""\bSecItem(Add|CopyMatching|Update|Delete)\b""").containsMatchIn(code(it.relativeTo(root).path)) }
            .map { it.name }
        assertEquals(listOf("IosKeychain.kt"), callers)
    }
}
