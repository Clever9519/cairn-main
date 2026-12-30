package com.cairnlabs.core.backup.auto

/*
 * The iPhone's Google Drive sync (docs/ios/DRIVE_SYNC_PLAN.md, section 4), whole and switched off. A source test
 * holds what they are now, and that nothing else reads the Google client ID.
 */

/**
 * Google Drive on iPhone. False: the app behaves as if it had no Google client ID. Nobody can sign in, restore from Google Drive or turn Drive backup
 * on, and nothing is sent. Not true before the owner's test on their Android phone has passed.
 */
const val IOS_DRIVE_SYNC: Boolean = false

/**
 * Whether a run without keys may use Google Drive while the vault is locked. **Off in this version** (Owner, 2026-12-29); a later step. False: nothing
 * at all is sent while it is locked, and iPhone is asked for no time in the background for it.
 */
const val IOS_DRIVE_KEYLESS_RUNS: Boolean = false
