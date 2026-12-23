package com.cairnlabs.core.protection

import com.cairnlabs.core.unlock.UnlockKind

/**
 * [text] as a pattern vault should say it (P21.11): the second secret is then a pattern, so "duress PIN" reads
 * "duress pattern". [kind] is the unlock screen's (`unlock.kind`, one file for the install), which the duress secret
 * is set up in, so every area reads the same (THREAT_MODEL T5). A PIN vault, or an unknown kind, reads as written.
 * A known limit (P21.12): after Change pattern or PIN, an older duress secret keeps its kind, which is recorded
 * nowhere, so the word can then name the other one.
 */
fun duressWording(text: String, kind: UnlockKind?): String =
    if (kind != UnlockKind.PATTERN) text else text.replace("duress PIN", "duress pattern").replace("Duress PIN", "Duress pattern")
