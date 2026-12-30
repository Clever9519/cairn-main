package com.cairnlabs.core.engine

import com.cairnlabs.core.format.BackupReader
import com.cairnlabs.core.io.RandomAccessSource

/**
 * "Verify backup": true if [source] is a complete, unaltered backup file.
 *
 * Needs no phrase and no key (spec §10). It streams the whole file and checks
 * the trailer's hash, so a backup that rotted, or was cut off while being
 * written or copied, is found before the day it is needed. It proves the
 * file is intact, not that a given phrase opens it. Either format: a v2
 * backup (spec v2 §15, what the app writes since P14.7) or a v1 one.
 */
fun verifyBackup(source: RandomAccessSource): Boolean =
    com.cairnlabs.core.format.v2.BackupV2.verify(source) || BackupReader.verify(source)
