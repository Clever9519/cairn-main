package com.cairnlabs.core.ui

/**
 * The privacy policy shown inside the app (P36.1), in short sections. Corrected for the
 * Android app against CLAUDE.md rules 3 to 7 and docs/THREAT_MODEL.md. A change in what the app does changes this
 * text too. No web addresses with a scheme: the build's network check reads source lines, and nothing here opens.
 */
internal object PrivacyPolicyText {
    class Section(val heading: String, val paragraphs: List<String>)

    const val TITLE = "Privacy policy"
    const val EFFECTIVE = "Effective date: 30 December 2026"

    val sections: List<Section> = listOf(
        Section(
            "In short",
            listOf(
                "Cairn does not collect, store or sell your personal data. Your photos, videos, documents, audio and notes are encrypted on your phone, and we run no servers that could receive them.",
                "Account: none. You never sign up or sign in to Cairn.",
                "Your vault content: encrypted and kept on your phone, unless you back it up, share it or export it. We cannot see it.",
                "Analytics, tracking, ads: none.",
                "Backup: optional, chosen by you, encrypted before it leaves your phone.",
                "Purchases: none. This test copy is not on Google Play.",
                "Support emails: none. The address in this test copy is only a placeholder.",
            ),
        ),
        Section(
            "Who we are",
            listOf(
                "Cairn (package name com.cairnlabs.app) is a test copy. Cairn Labs is only the name used for it, not a registered business. In this policy, \"we\" and \"us\" mean Cairn Labs, and \"you\" means anyone who uses Cairn.",
            ),
        ),
        Section(
            "What is kept on your phone",
            listOf(
                "Photos and videos, documents, scans and other files, audio, notes, checklists and journal entries, intruder photos, the unlock history, and your albums, favourites and per-item notes are stored encrypted in the app's private storage.",
                "A few things the app needs before you unlock are stored there unencrypted: some settings, the count of wrong tries and, with Drive backup on, the email of the backup account.",
                "Cairn encrypts with libsodium. Your unlock code (PIN or pattern) and, where you set them up, your 12 recovery words protect the keys, with the help of the Android Keystore on your phone. We never receive your unlock code, your recovery words or your keys. You can save your recovery words as a file, in a place you choose.",
                "Photos and videos taken with Cairn's camera are not saved to your phone's gallery. While a video records, while you share a file or open it in another app, and while you use the phone's own camera app, an unencrypted temporary copy is kept in a private folder and then deleted.",
                "Android's own cloud backup is turned off for Cairn. If you uninstall Cairn or clear its data, the vault on that phone is deleted. Only a backup you made can bring it back.",
            ),
        ),
        Section(
            "What leaves your phone when you ask",
            listOf(
                "A file you share, export or open in another app goes to that app or place without the vault's encryption, and what happens to it there is outside Cairn's control. The phone's own camera app is also another app, which Cairn cannot control.",
                "An email you send from this page opens in your mail app.",
            ),
        ),
        Section(
            "Permissions",
            listOf(
                "Camera: taking photos, videos and document scans, and the intruder photo if you turn it on.",
                "Microphone: recording video with sound, and audio recordings.",
                "No storage or gallery permission: to import or export, Android's own picker opens and Cairn gets only what you choose there.",
                "Biometrics: unlocking with your fingerprint, if you turn it on. Your fingerprint data stays with Android and is never shared with Cairn.",
                "Notifications: showing that a backup is running. Backup reminders appear inside the app.",
                "Motion sensors (no permission needed): panic lock when you lay the phone face down or shake it, if you turn it on.",
                "Internet: only for Google Drive backup (while it is on, while you turn it on, and while you restore from Google Drive on a new start), for Google Play Billing, and to download a Smart feature's model when you turn it on.",
                "Turning on a Smart feature downloads its model once from the app's model host over HTTPS. Nothing about you or your photos is sent: the request asks only for the file, which is the same for everyone, and the app checks the file before using it.",
                "The intruder photo is taken with the front camera after wrong unlock attempts, only if you turn it on. It is saved inside your vault. Cairn does not send it anywhere on its own; like other photos in the vault, it is part of a backup you make.",
            ),
        ),
        Section(
            "Backup",
            listOf(
                "Backup is off until you turn it on, and you decide where it goes. Cairn encrypts it before it leaves your phone. To restore it you need your 12 recovery words. Whoever can see a backup can tell when it was made or changed, how many items it holds and their rough sizes, but cannot read them without the words.",
                "File or folder backup: Cairn writes an encrypted backup to a place you choose. We never receive it.",
                "Google Drive backup: you sign in with your own Google account and allow Cairn to save backup files to your Drive. Cairn asks only for its own hidden app folder in your Drive (the drive.appdata permission), so it cannot see or change your other Drive files. It also reads your account's email address, to show which account the backup uses. The backup sits in your Google account, not ours, and Google stores it under Google's Privacy Policy (policies.google.com/privacy). Google learns that you use Cairn's backup and when it uploads, but cannot read the contents.",
                "If you back up to Google Drive, Cairn asks Google how much storage your account has and how much is used, so it can show you how full it is. This is not sent to us or anyone else.",
                "To delete a file or folder backup, delete the file. A Drive backup can be deleted from Cairn's automatic backup page, or in Google Drive's settings under Manage apps. You can also remove Cairn's access in your Google account settings.",
            ),
        ),
        Section(
            "Purchases",
            listOf(
                "This test copy is not on Google Play, so nothing can be bought in it, and we receive no payment details.",
                "Cairn asks Google Play whether Pro is owned when the app comes to the screen, and talks to Google Play otherwise only while the Pro page or a purchase is open.",
                "Google Play Billing, the component Google provides for purchases inside apps, sends its own usage logs to Google, covered by Google's Privacy Policy. They contain nothing from your vault.",
            ),
        ),
        Section(
            "Support emails and Google Play statistics",
            listOf(
                "The address in this test copy is only a placeholder. Nobody receives or reads what is sent to it, so please send nothing there.",
                "This copy is not on Google Play, so Google passes us no statistics about it. Cairn contains no analytics or crash-reporting tools.",
            ),
        ),
        Section(
            "Website and iPhone waitlist",
            listOf(
                "This test copy has no website and no waitlist.",
            ),
        ),
        Section(
            "Children",
            listOf("Cairn is meant for adults aged 18 and over. We do not knowingly collect any information from children."),
        ),
        Section(
            "Deleting your data",
            listOf(
                "Delete items inside Cairn. Items in Recently deleted are removed for good when you delete them there or after 30 days.",
                "Uninstall Cairn or clear its data to delete the vault on that phone. Delete your backups as described under Backup.",
                "Because we hold no copy of your vault, we cannot delete it for you, and we cannot recover it for you.",
            ),
        ),
        Section(
            "Security and its limits",
            listOf(
                "Cairn protects the vault with encryption, an unlock code, optional fingerprint unlock and blocked screenshots of its own screens. No app can protect against everything. Cairn cannot stop someone from photographing your screen, cannot protect items you have shared or exported, and cannot protect a phone that already has harmful software on it.",
                "If you lose both your unlock code and your 12 recovery words, and fingerprint unlock cannot open the vault, nobody, including us, can open it.",
            ),
        ),
        Section(
            "Your rights",
            listOf(
                "Depending on where you live, laws such as the EU General Data Protection Regulation give you rights over personal data held about you, including access, correction and deletion. We hold none about you: Cairn sends us nothing, and this test copy has no support mailbox, website or waitlist. You can also complain to the data protection authority where you live.",
            ),
        ),
        Section(
            "Changes to this policy",
            listOf(
                "If this policy changes, the new text and its new effective date come with the next build of Cairn.",
            ),
        ),
        Section(
            "Contact",
            listOf(
                "This test copy has no contact address that works. Please ask the person who gave you Cairn.",
                "The address in the app, $SUPPORT_EMAIL, is only a placeholder.",
            ),
        ),
    )
}
