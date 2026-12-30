package com.cairnlabs.core.unlock

/**
 * The words for the phone's biometric unlock (P33.6): Android's fingerprint, or the iPhone's Face ID or Touch ID. Every
 * screen and message that names it reads it here, so one app says "fingerprint" and the other "Face ID". Android never
 * sets it: its words are exactly the ones it always had. The iPhone host sets it once at start, before any screen.
 */
object BiometricWords {
    /** The words in use. Main thread writes it once at start; read anywhere. */
    @kotlin.concurrent.Volatile
    var now: Words = Words.FINGERPRINT

    /**
     * @property name in a sentence: "Use fingerprint", "Turn on Face ID".
     * @property capital at the start of a sentence: "Fingerprint is off after a restore."
     * @property unlock the feature, at the start: "Fingerprint unlock", "Face ID".
     * @property unlockInText the feature inside a sentence: "turn fingerprint unlock off", "turn Face ID off".
     * @property yours at the start: "Your fingerprint opens this vault", "Face ID opens this vault".
     * @property yoursInText inside a sentence: "with your fingerprint", "with Face ID".
     * @property theOne inside a sentence: "the fingerprint is not offered", "Face ID is not offered".
     * @property whatChanged what changing turns it off: "the phone's fingerprints or screen lock".
     * @property system who handles the misses: "Android", "iOS".
     */
    data class Words(
        val name: String,
        val capital: String,
        val unlock: String,
        val unlockInText: String,
        val yours: String,
        val yoursInText: String,
        val theOne: String,
        val whatChanged: String,
        val system: String,
    ) {
        companion object {
            val FINGERPRINT = Words(
                name = "fingerprint",
                capital = "Fingerprint",
                unlock = "Fingerprint unlock",
                unlockInText = "fingerprint unlock",
                yours = "Your fingerprint",
                yoursInText = "your fingerprint",
                theOne = "the fingerprint",
                whatChanged = "the phone's fingerprints or screen lock",
                system = "Android",
            )

            /** [name] is "Face ID" or "Touch ID", as the iPhone has. */
            fun iphone(name: String, whatChanged: String) = Words(
                name = name,
                capital = name,
                unlock = name,
                unlockInText = name,
                yours = name,
                yoursInText = name,
                theOne = name,
                whatChanged = whatChanged,
                system = "iOS",
            )
        }
    }
}
