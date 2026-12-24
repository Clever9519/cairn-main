package com.cairnlabs.core.ui

/**
 * The privacy policy shown inside the app (P36.1), in short sections. From the website's policy, corrected for the
 * Android app against CLAUDE.md rules 3 to 7 and docs/THREAT_MODEL.md. A change in what the app does changes this
 * text too. No web addresses with a scheme: the build's network check reads source lines, and nothing here opens.
 */
internal object PrivacyPolicyText {
    class Section(val heading: String, val paragraphs: List<String>)

    const val TITLE = "Privacy policy"
    const val EFFECTIVE = "Effective date: 11 December 2026"

    val sections: List<Section> = listOf(
        Section(
            "In short",
            listOf(
                "Cairn does not collect, store or sell your personal data. Your photos, videos, documents, audio and notes are encrypted on your phone, and we run no servers that could receive them.",
                "Account: none. You never sign up or sign in to Cairn.",
                "Your vault content: encrypted and kept on your phone, unless you back it up, share it or export it. We cannot see it.",
                "Analytics, tracking, ads: none.",
                "Backup: optional, chosen by you, encrypted before it leaves your phone.",
                "Purchases: handled by Google Play. We never see your card or bank details.",
                "Support emails: only what you choose to send us.",
            ),
        ),
        Section(
            "Who we are",
            listOf(
                "Cairn (package name com.cairnlabs.app) is made by Cairn Labs, a sole proprietorship based in Bengaluru, Karnataka, India. In this policy, \"we\" and \"us\" mean Cairn Labs, and \"you\" means anyone who uses Cairn.",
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
                "Internet: only for Google Drive backup (while it is on, while you turn it on, and while you restore from Google Drive on a new start), and for Google Play Billing.",
                "The intruder photo is taken with the front camera after wrong unlock attempts, only if you turn it on. It is saved inside your vault. Cairn does not send it anywhere on its own; like other photos in the vault, it is part of a backup you make.",
            ),
        ),
        Section(
            "Backup",
            listOf(
                "Backup is off until you turn it on, and you decide where it goes. Cairn encrypts it before it leaves your phone. To restore it you need your 12 recovery words. Whoever can see a backup can tell when it was made or changed, how many items it holds and their rough sizes, but cannot read them without the words.",
                "File or folder backup: Cairn writes an encrypted backup to a place you choose. We never receive it.",
                "Google Drive backup: you sign in with your own Google account and allow Cairn to save backup files to your Drive. Cairn asks only for its own hidden app folder in your Drive (the drive.appdata permission), so it cannot see or change your other Drive files. It also reads your account's email address, to show which account the backup uses. The backup sits in your Google account, not ours, and Google stores it under Google's Privacy Policy (policies.google.com/privacy). Google learns that you use Cairn's backup and when it uploads, but cannot read the contents.",
                "To delete a file or folder backup, delete the file. A Drive backup can be deleted from Cairn's automatic backup page, or in Google Drive's settings under Manage apps. You can also remove Cairn's access in your Google account settings.",
            ),
        ),
        Section(
            "Purchases",
            listOf(
                "Cairn Pro is a one-time purchase through Google Play Billing. Google handles the payment under Google's Privacy Policy. We never receive your card, UPI or bank details.",
                "Google may share limited transaction details with us, such as an order number, the product, the price, the date and the country of purchase. We use these only for refunds, accounting and tax.",
                "Cairn asks Google Play whether Pro is owned when the app comes to the screen, and talks to Google Play otherwise only while the Pro page or a purchase is open.",
                "Google Play Billing, the component Google provides for purchases inside apps, sends its own usage logs to Google, covered by Google's Privacy Policy. They contain nothing from your vault.",
                "Testers may receive a Google Play promo code for Cairn Pro. Redeeming it is handled entirely by Google Play.",
            ),
        ),
        Section(
            "Support emails and Google Play statistics",
            listOf(
                "If you email us, we receive your email address and whatever you choose to write or attach. We use it only to reply to you, and we delete support emails within 12 months of the conversation ending, unless the law requires us to keep them longer. Please never send us vault content, recovery words or unlock codes.",
                "Google Play gives every developer combined statistics, such as install counts, ratings, and crash and performance reports from users who chose to share diagnostics with Google. They come from Google, not from Cairn, and do not include your vault content. Cairn contains no analytics or crash-reporting tools.",
            ),
        ),
        Section(
            "Website and iPhone waitlist",
            listOf(
                "This policy also covers cairn.example.com.",
                "The website sets no cookies, loads no advertising or social media trackers and runs no analytics. It is hosted by Cloudflare, which processes standard server logs (such as IP address and browser type) to deliver and protect the site, and keeps them for a limited time under its own privacy policy. We do not use these logs to identify you.",
                "If you join the iPhone waitlist, we store your email address, the page you joined from, the time you joined and confirmed, and your answer to the optional question if you give one. We use your address only to send one confirmation email and one email when Cairn launches on iPhone. We delete unconfirmed addresses after 7 days, and the whole list after the launch email. You can remove yourself at any time at cairn.example.com/iphone/remove. Sign-ups are not open yet. Before they open, we will name the services that send the emails (with open and click tracking turned off) and store the list, and update the effective date. We never sell, rent or share waitlist addresses.",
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
                "Uninstall Cairn or clear its data to delete the vault on that phone. Delete your backups as described under Backup. Email us to delete support emails you sent.",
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
                "Depending on where you live, laws such as India's Digital Personal Data Protection Act, 2023 and the EU General Data Protection Regulation give you rights over personal data held about you, including access, correction and deletion. The only personal data we may hold is in support emails, the limited purchase details Google shares with us, and the iPhone waitlist. To use your rights, email support@example.com. You can also complain to the data protection authority where you live.",
            ),
        ),
        Section(
            "Changes to this policy",
            listOf(
                "If we change this policy, we will update the effective date and publish the new version at cairn.example.com/privacy. If a change affects how your data is handled, we will also tell you in the app before it takes effect.",
            ),
        ),
        Section(
            "Contact",
            listOf(
                "Cairn Labs, Bengaluru, Karnataka, India. Email: support@example.com",
                "Grievance contact: Owner, $SUPPORT_EMAIL",
            ),
        ),
    )
}
