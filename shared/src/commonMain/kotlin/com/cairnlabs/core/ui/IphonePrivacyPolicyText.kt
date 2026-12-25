package com.cairnlabs.core.ui

/**
 * The iPhone app's own privacy policy (P33.22 item 14), in the shape of Android's [PrivacyPolicyText].
 *
 * **Owner must read it before anyone else gets the app.** It says only what this build does (CLAUDE.md, "Security rules
 * on iPhone"): a change in what the app does changes this text in the same commit, above all P33.14b (Google Drive and
 * iCloud), P33.15 (camera while locked, widgets) and P33.16 (purchases). No web address has a scheme: nothing here opens.
 */
object IphonePrivacyPolicyText {
    class Section internal constructor(val heading: String, val paragraphs: List<String>)

    const val TITLE = "Privacy Policy"
    const val EFFECTIVE = "Effective date: 24 December 2026"

    /** Android's own section where the facts are the same on both phones. */
    private fun shared(heading: String): Section =
        PrivacyPolicyText.sections.single { it.heading == heading }.let { Section(it.heading, it.paragraphs) }

    /** @param coversRecording this build hides its screens while the screen is recorded (`COVER_WHILE_RECORDING`). */
    internal fun sections(coversRecording: Boolean): List<Section> = listOf(
        Section(
            "In short",
            listOf(
                "Cairn does not collect, store or sell your personal data. Your photos, videos, documents, audio and notes are encrypted on your iPhone, and we run no servers that could receive them.",
                "Account: none. You never sign up or sign in to Cairn.",
                "Your vault content: encrypted and kept on your iPhone, unless you back it up, share it or export it. We cannot see it.",
                "Analytics, tracking, ads: none.",
                "Internet: only for Google Drive backup, while it is on and while you turn it on.",
                "Backup: optional, encrypted before it is written to a folder you choose or to your own Google Drive.",
                "Purchases: none in this version.",
                "Support emails: only what you choose to send us.",
            ),
        ),
        Section(
            "Who we are",
            listOf(
                "Cairn for iPhone is made by Cairn Labs, a sole proprietorship based in Bengaluru, Karnataka, India. In this policy, \"we\" and \"us\" mean Cairn Labs, and \"you\" means anyone who uses Cairn.",
            ),
        ),
        Section(
            "What is kept on your iPhone",
            listOf(
                "Photos and videos, documents, scans and other files, audio, notes, checklists and journal entries, the unlock history if you turn it on, and your albums, favourites and per-item notes are stored encrypted in the app's private storage.",
                "A few things the app needs before you unlock are stored there without the vault's encryption: some settings, the count of wrong tries, which first steps are done and, with automatic backup on, the name and place of your backup folder, the Google account Drive backup uses, and when each was last used.",
                "Cairn encrypts with libsodium. Your unlock code (PIN or pattern) and your 12 recovery words protect the keys, with the help of a key made in your iPhone's Secure Enclave, which cannot leave it. What Cairn keeps in the iPhone's Keychain is for this iPhone only and is not synced to iCloud Keychain. With Google Drive backup on, that includes the key Google gives Cairn to renew its access, so backups can run while the iPhone is locked; turning Drive backup off or erasing the vault deletes it. We never receive your unlock code, your recovery words or your keys. You can save your recovery words as a file, in a place you choose.",
                "Photos and videos taken with Cairn's camera are not saved to the Photos app. While a video records, while a video you picked is being added, and while you share, export or open a file in another app, a temporary copy without the vault's encryption is kept in a private folder and then deleted. Copies left behind are deleted when the vault locks and when the app starts.",
                "Cairn marks its files so that iOS leaves them out of iCloud Backup and computer backups. Apple does not promise that the mark is always followed. The vault's content is encrypted either way.",
                "If you delete Cairn, the vault on that iPhone is deleted. iOS can keep the app's Keychain items after that. They hold none of your content, and Cairn deletes them the next time it starts without a vault. Only a backup you made can bring a deleted vault back.",
            ),
        ),
        Section(
            "What leaves your iPhone when you ask",
            listOf(
                "A file you share, export or open in another app goes to that app or place without the vault's encryption, and what happens to it there is outside Cairn's control.",
                "An email you send from this page opens in your mail app. Cairn fills in only our address and the subject. Without a mail app, our address is copied instead.",
            ),
        ),
        Section(
            "Permissions",
            listOf(
                "Camera: taking photos, videos and document scans.",
                "Microphone: recording video with sound, and audio recordings.",
                "Photos: Cairn does not ask for access to your photo library. To add something, Apple's own picker opens and Cairn gets only what you choose there. The originals stay in Photos until you delete them.",
                "Files: Apple's own picker opens, and Cairn gets only the files or the folder you choose. After adding files it can offer to delete the originals, and does so only if you say yes.",
                "Face ID or Touch ID: unlocking, if you turn it on. Your face and touch data stay with Apple's system and are never shared with Cairn.",
                "Motion sensors: locking when you shake the iPhone or lay it face down, if you turn it on, and showing in the camera whether the iPhone is level. The readings are not kept.",
                "Notifications: none. Backup reminders appear inside the app.",
                "Background time: with automatic backup on, iOS may let Cairn finish a copy while it is closed. The vault stays locked, and only encrypted files are copied.",
                "Network: Cairn reads whether the iPhone is on Wi-Fi or mobile data, so Google Drive backup can wait for Wi-Fi. It connects to nothing for this.",
            ),
        ),
        Section(
            "Backup",
            listOf(
                "Backup is off until you turn it on, and you decide where it goes. Cairn encrypts it before it is written. To restore it you need your 12 recovery words. Whoever can see a backup can tell when it was made or changed, how many items it holds and their rough sizes, but cannot read them without the words.",
                "Cairn writes the backup to a folder you choose: by itself while automatic backup is on, or as one file when you ask. We never receive it.",
                "The folder can be on your iPhone, in iCloud Drive or in another company's app. If it is not on your iPhone alone, that company stores the encrypted files under its own privacy policy, and its app or iOS uploads them, not Cairn.",
                "Google Drive backup: you sign in once with your own Google account, on Google's own page in Apple's secure sheet, and allow Cairn to save backup files to your Drive. Cairn asks only for its own hidden app folder in your Drive (the drive.appdata permission), so it cannot see or change your other Drive files. It also reads your account's email address, to show which account the backup uses. Cairn talks only to Google's Drive and sign-in addresses. The backup sits in your Google account, not ours, and Google stores it under Google's Privacy Policy (policies.google.com/privacy). Google learns that you use Cairn's backup and when it uploads, but cannot read the contents.",
                "To delete a folder backup, delete its file or folder in the Files app. Turning automatic backup off leaves the copy in the folder. A Drive backup can be deleted from Cairn's Backup page, or in Google Drive's settings under Manage apps. You can also remove Cairn's access in your Google account settings.",
            ),
        ),
        Section(
            "Purchases",
            listOf(
                "This version of Cairn sells nothing, and we receive no payment details. If that changes, we will update this policy first.",
            ),
        ),
        Section(
            "Support emails and Apple's statistics",
            listOf(
                "If you email us, we receive your email address and whatever you choose to write or attach. We use it only to reply to you, and we delete support emails within 12 months of the conversation ending, unless the law requires us to keep them longer. Please never send us vault content, recovery words or unlock codes.",
                "Apple gives developers statistics about their apps in the App Store, such as download counts, ratings, and usage and crash reports from people who chose to share them with developers. They come from Apple, not from Cairn, and do not include your vault content. Cairn contains no analytics or crash-reporting tools.",
                "If you test Cairn through Apple's TestFlight, Apple also passes us how often you opened it, when you installed it and which version, its crashes, the feedback you send, details such as your device model and, if we invited you by email or you add it to your feedback, your name and email address.",
            ),
        ),
        shared("Website and iPhone waitlist"),
        shared("Children"),
        Section(
            "Deleting your data",
            listOf(
                "Delete items inside Cairn. Items in Recently Deleted are removed for good when you delete them there or after 30 days.",
                "Delete Cairn from your iPhone to delete the vault on it. Delete your backups as described under Backup. Email us to delete support emails you sent.",
                "Because we hold no copy of your vault, we cannot delete it for you, and we cannot recover it for you.",
            ),
        ),
        Section(
            "Security and its limits",
            listOf(
                "Cairn protects the vault with encryption, an unlock code and optional Face ID or Touch ID. No app can protect against everything. Cairn cannot stop someone from photographing your screen, cannot protect items you have shared or exported, and cannot protect an iPhone that already has harmful software on it.",
                "iOS does not let an app block screenshots. A screenshot of Cairn goes to Photos, outside the vault, and may then be in iCloud Photos. After a screenshot of your vault, Cairn reminds you of this, once each time you unlock.",
                if (coversRecording) {
                    "Cairn covers its screens when it is not the app in use, and while the screen is recorded, mirrored or shared."
                } else {
                    "Cairn covers its screens when it is not the app in use. This version does not cover them while the screen is recorded, mirrored or shared, so a recording shows what you open."
                },
                "If you lose both your unlock code and your 12 recovery words, and Face ID or Touch ID cannot open the vault, nobody, including us, can open it.",
            ),
        ),
        Section(
            "Your rights",
            listOf(
                "Depending on where you live, laws such as India's Digital Personal Data Protection Act, 2023 and the EU General Data Protection Regulation give you rights over personal data held about you, including access, correction and deletion. The only personal data we may hold is in support emails, what Apple passes us about TestFlight testers, and the iPhone waitlist. To use your rights, email support@example.com. You can also complain to the data protection authority where you live.",
            ),
        ),
        shared("Changes to this policy"),
        shared("Contact"),
    )
}
