package com.cairnlabs.core.io

import com.cairnlabs.core.engine.VaultPaths

/** Apple's file protection classes the app uses (CLAUDE.md, rule 6 on iPhone). */
enum class FileProtection {
    /** Readable only while the phone is unlocked. */
    COMPLETE,

    /** As [COMPLETE], but a file already open may still be written after the phone locks: a recording. */
    COMPLETE_UNLESS_OPEN,

    /** Readable once the phone has been unlocked after a restart: encrypted files, for automatic backup. */
    UNTIL_FIRST_UNLOCK,
    ;

    companion object {
        /**
         * The class of the file or folder at [path], relative to its root. The plaintext folders get the strict ones.
         * Everything else the app stores is encrypted or says nothing about the vault's contents.
         */
        fun of(path: String): FileProtection = when (path.substringBefore('/')) {
            VaultPaths.SHARE, VaultPaths.CAPTURE -> COMPLETE
            VaultPaths.REC -> COMPLETE_UNLESS_OPEN
            else -> UNTIL_FIRST_UNLOCK
        }
    }
}
