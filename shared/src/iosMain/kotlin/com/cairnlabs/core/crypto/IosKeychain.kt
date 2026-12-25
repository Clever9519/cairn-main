package com.cairnlabs.core.crypto

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDataAppendBytes
import platform.CoreFoundation.CFDataCreateMutable
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataGetMutableBytePtr
import platform.CoreFoundation.CFDataGetTypeID
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFGetTypeID
import platform.CoreFoundation.CFMutableDataRef
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRetain
import platform.LocalAuthentication.LAContext
import platform.Security.SecAccessControlCreateWithFlags
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.kSecAccessControlBiometryCurrentSet
import platform.Security.kSecAttrAccessControl
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly
import platform.Security.kSecAttrAccessibleWhenUnlockedThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecAttrSynchronizable
import platform.Security.kSecAttrSynchronizableAny
import platform.Security.kSecClass
import platform.Security.kSecClassCertificate
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecClassIdentity
import platform.Security.kSecClassInternetPassword
import platform.Security.kSecClassKey
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecUseAuthenticationContext
import platform.Security.kSecValueData
import platform.posix.memset

/**
 * [KeychainStore] on iPhone: the Security framework's C calls (P33.4 job C; CLAUDE.md, rule 2 on iPhone).
 *
 * - **Every item** is a generic password under [SERVICE], **"this device only"** and **`kSecAttrSynchronizable` false**,
 *   so it never goes to iCloud Keychain or another phone. There are three protections:
 *   [KeychainCodes.PROTECTION_DEVICE_KEY] is `kSecAttrAccessibleWhenUnlockedThisDeviceOnly` (the Enclave key's wrapped
 *   form, VAULT_FORMAT §25.2); [KeychainCodes.PROTECTION_FACE_ID] is `kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly`
 *   with access control `biometryCurrentSet` and no passcode fallback (the Face ID slot's key, §25.3);
 *   [KeychainCodes.PROTECTION_AFTER_FIRST_UNLOCK] is `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly` (Google Drive's
 *   renewal key, build 22, read by a background backup while the phone is locked).
 * - **Memory:** every Core Foundation object made here is released in `finally`. A value written goes through one
 *   mutable `CFData` of our own, wiped before release. A value read is copied once into a new `ByteArray` (the
 *   caller's, who wipes it) and the `CFData` iOS returned is released. **That `CFData` is iOS's own copy and cannot be
 *   wiped**, as with CryptoKit's copies: it is immutable, and writing into it is undefined behaviour. It is dropped at
 *   once.
 * - [probe] never shows a prompt: its `LAContext` has `interactionNotAllowed`, and it asks for no data.
 * - Never throws: every failure is an `OSStatus`.
 *
 * Thread: any. The unlock calls it on the vault's worker.
 */
internal class IosKeychain : KeychainStore {

    override fun read(account: String, authContext: Any?, statusOut: IntArray): ByteArray? {
        statusOut[0] = PARAM
        val context = when (authContext) {
            null -> null
            is LAContext -> authContext
            else -> return null
        }
        val cf = CfObjects()
        try {
            val query = itemQuery(cf, account) ?: return failed(statusOut, ALLOCATE)
            CFDictionaryAddValue(query, kSecReturnData, kCFBooleanTrue)
            CFDictionaryAddValue(query, kSecMatchLimit, kSecMatchLimitOne)
            if (context != null) {
                // The LAContext that already passed Face ID: iOS asks for no second face.
                val bridged = cf.own(CFBridgingRetain(context)) ?: return failed(statusOut, ALLOCATE)
                CFDictionaryAddValue(query, kSecUseAuthenticationContext, bridged)
            }
            return memScoped {
                val result = alloc<CFTypeRefVar>()
                val status = SecItemCopyMatching(query, result.ptr)
                val found = cf.own(result.value)
                when {
                    status != KeychainCodes.SUCCESS -> failed(statusOut, status)
                    found == null || CFGetTypeID(found) != CFDataGetTypeID() -> failed(statusOut, DECODE)
                    else -> {
                        val value = copyOut(found.reinterpret())
                        statusOut[0] = KeychainCodes.SUCCESS
                        value
                    }
                }
            }
        } catch (_: Exception) {
            return failed(statusOut, INTERNAL)
        } finally {
            cf.releaseAll()
        }
    }

    override fun write(account: String, value: ByteArray, protection: Int): Int {
        if (protection != KeychainCodes.PROTECTION_DEVICE_KEY && protection != KeychainCodes.PROTECTION_FACE_ID &&
            protection != KeychainCodes.PROTECTION_AFTER_FIRST_UNLOCK
        ) return PARAM
        val cf = CfObjects()
        var data: CFMutableDataRef? = null
        try {
            val query = itemQuery(cf, account) ?: return ALLOCATE
            data = CFDataCreateMutable(null, value.size.convert()) ?: return ALLOCATE
            if (value.isNotEmpty()) {
                value.usePinned { CFDataAppendBytes(data, it.addressOf(0).reinterpret(), value.size.convert()) }
            }
            CFDictionaryAddValue(query, kSecValueData, data)
            when (protection) {
                KeychainCodes.PROTECTION_DEVICE_KEY ->
                    CFDictionaryAddValue(query, kSecAttrAccessible, kSecAttrAccessibleWhenUnlockedThisDeviceOnly)
                KeychainCodes.PROTECTION_AFTER_FIRST_UNLOCK ->
                    CFDictionaryAddValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
                KeychainCodes.PROTECTION_FACE_ID -> {
                    // Released only by a face or finger enrolled now; dropped by iOS if the passcode is removed.
                    val access = cf.own(
                        SecAccessControlCreateWithFlags(
                            null,
                            kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly,
                            kSecAccessControlBiometryCurrentSet,
                            null,
                        ),
                    ) ?: return ALLOCATE
                    CFDictionaryAddValue(query, kSecAttrAccessControl, access)
                }
            }
            var status = SecItemAdd(query, null)
            if (status == KeychainCodes.DUPLICATE_ITEM) {
                // Replaces the old item, with this item's own protection (an update would keep the old access control).
                val removed = delete(account)
                if (removed != KeychainCodes.SUCCESS && removed != KeychainCodes.ITEM_NOT_FOUND) return removed
                status = SecItemAdd(query, null)
            }
            return status
        } catch (_: Exception) {
            return INTERNAL
        } finally {
            data?.let {
                wipe(it)
                CFRelease(it)
            }
            cf.releaseAll()
        }
    }

    override fun probe(account: String): Int {
        val cf = CfObjects()
        val context = LAContext().apply { interactionNotAllowed = true }
        try {
            val query = itemQuery(cf, account) ?: return ALLOCATE
            val bridged = cf.own(CFBridgingRetain(context)) ?: return ALLOCATE
            CFDictionaryAddValue(query, kSecUseAuthenticationContext, bridged)
            // No kSecReturn… key: iOS only says whether the item is there, and decrypts nothing.
            return SecItemCopyMatching(query, null)
        } catch (_: Exception) {
            return INTERNAL
        } finally {
            cf.releaseAll()
            context.invalidate()
        }
    }

    override fun delete(account: String): Int {
        val cf = CfObjects()
        try {
            val query = itemQuery(cf, account) ?: return ALLOCATE
            return SecItemDelete(query)
        } catch (_: Exception) {
            return INTERNAL
        } finally {
            cf.releaseAll()
        }
    }

    override fun deleteAll(): Int {
        var worst = KeychainCodes.SUCCESS
        for (itemClass in listOf(kSecClassGenericPassword, kSecClassInternetPassword, kSecClassCertificate, kSecClassKey, kSecClassIdentity)) {
            val cf = CfObjects()
            val status = try {
                val query = cf.own(newDictionary())
                if (query == null) {
                    ALLOCATE
                } else {
                    CFDictionaryAddValue(query, kSecClass, itemClass)
                    // Synchronisable or not: whatever an older build or another version may have left.
                    CFDictionaryAddValue(query, kSecAttrSynchronizable, kSecAttrSynchronizableAny)
                    SecItemDelete(query)
                }
            } catch (_: Exception) {
                INTERNAL
            } finally {
                cf.releaseAll()
            }
            if (status != KeychainCodes.SUCCESS && status != KeychainCodes.ITEM_NOT_FOUND && worst == KeychainCodes.SUCCESS) {
                worst = status
            }
        }
        return worst
    }

    /**
     * The one query every call on [account] starts from: a generic password, [SERVICE], [account], **never
     * synchronised**. Null if Core Foundation could not allocate.
     */
    private fun itemQuery(cf: CfObjects, account: String): CFMutableDictionaryRef? {
        val query = cf.own(newDictionary()) ?: return null
        val service = cf.own(CFStringCreateWithCString(null, SERVICE, kCFStringEncodingUTF8)) ?: return null
        val name = cf.own(CFStringCreateWithCString(null, account, kCFStringEncodingUTF8)) ?: return null
        CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
        CFDictionaryAddValue(query, kSecAttrService, service)
        CFDictionaryAddValue(query, kSecAttrAccount, name)
        CFDictionaryAddValue(query, kSecAttrSynchronizable, kCFBooleanFalse)
        return query
    }

    private fun newDictionary(): CFMutableDictionaryRef? =
        CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)

    /**
     * A new array with [data]'s bytes, read once. [data] is the immutable `CFData` iOS returned: it is only read, never
     * written (see the class comment), and the caller releases it.
     */
    private fun copyOut(data: CFDataRef): ByteArray {
        val length = CFDataGetLength(data).toInt()
        if (length <= 0) return ByteArray(0)
        val bytes = CFDataGetBytePtr(data) ?: return ByteArray(0)
        return bytes.readBytes(length)
    }

    /**
     * Overwrites the mutable `CFData` this class made (`CFDataCreateMutable`) with zeros, before it is released.
     *
     * Plain `memset` from `platform.posix`: `memset_s` is declared by Apple's headers only under conditions cinterop may
     * not meet, and libsodium's `sodium_memzero` is not reachable from `iosMain` (its only C binding, `vaultPwhash`, is
     * built on a Mac only). The store cannot be dropped as dead: `CFRelease`, an opaque call that can read the bytes,
     * follows it.
     */
    private fun wipe(data: CFMutableDataRef) {
        val length = CFDataGetLength(data)
        if (length <= 0) return
        val bytes = CFDataGetMutableBytePtr(data) ?: return
        memset(bytes, 0, length.convert())
    }

    private fun failed(statusOut: IntArray, status: Int): ByteArray? {
        statusOut[0] = status
        return null
    }

    /** The Core Foundation objects one call made (+1 each), released together. */
    private class CfObjects {
        private val owned = ArrayList<CPointer<*>>()

        fun <T : CPointer<*>> own(ref: T?): T? {
            if (ref != null) owned += ref
            return ref
        }

        fun releaseAll() {
            for (ref in owned.asReversed()) CFRelease(ref)
            owned.clear()
        }
    }

    companion object {
        /** Every item's `kSecAttrService`. Names neither the app nor its developer. */
        const val SERVICE = "vault.keys"

        /** `errSecParam`: an unknown protection, or an auth context that is not an `LAContext`. */
        const val PARAM = -50

        /** `errSecAllocate`. */
        const val ALLOCATE = -108

        /** `errSecDecode`: the item's value was not data. */
        const val DECODE = -26275

        /** `errSecInternal`: an unexpected error inside this class. */
        const val INTERNAL = -26276
    }
}
