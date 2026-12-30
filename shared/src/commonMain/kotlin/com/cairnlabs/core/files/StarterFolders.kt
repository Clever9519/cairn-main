package com.cairnlabs.core.files

import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.ObjectId

/**
 * P23.6: the folders a new vault and a new decoy start with on the Files tab, and the New folder ideas. A starter is an
 * ordinary folder (schema 7, [Album.forFiles]): renamed or deleted like any other, and known only by its name, so a
 * renamed one is an ordinary folder. Existing vaults get none. P24.2: a new vault gets one for each paper kind picked
 * on "What will you keep here?" ([com.cairnlabs.core.setup.KeepPicks]), or [StarterFolders.DEFAULT] when none is; a
 * decoy always gets [StarterFolders.DEFAULT].
 */
enum class StarterFolder(
    val folderName: String,
    val heading: String,
    val body: String,
    val examples: List<String>,
) {
    IDS(
        "IDs & cards",
        "Keep your IDs safe here",
        "Aadhaar, PAN, passport and licence copies, out of your gallery and chats.",
        listOf("Aadhaar", "PAN card", "Passport", "Driving licence"),
    ),
    HEALTH(
        "Health records",
        "Keep your health records safe here",
        "Only you can open them. They stay on this phone, encrypted, and go nowhere unless you back them up.",
        listOf("Prescriptions", "Lab reports", "Insurance card", "Vaccination record"),
    ),

    /** P24.2: made only when picked on "What will you keep here?". */
    MONEY(
        "Money & tax",
        "Keep your money papers safe here",
        "Bank papers, tax returns and policies, out of your gallery and chats.",
        listOf("Bank statements", "ITR", "Insurance policy", "Loan papers"),
    ),

    /** P24.2: as [MONEY]. */
    WORK(
        "Work & study",
        "Keep your certificates safe here",
        "Certificates, payslips and offer letters, out of your gallery and chats.",
        listOf("Certificates", "Payslips", "Offer letter", "Marksheets"),
    ),
}

object StarterFolders {
    /** What a new decoy gets, and a new vault when no paper kind was picked (P23.6). */
    val DEFAULT: List<StarterFolder> = listOf(StarterFolder.IDS, StarterFolder.HEALTH)

    /**
     * [folders] as new albums made at [createdAt], in that order; the tab lists newest first, so the first gets the
     * latest time. Each is made once, whatever [folders] repeats.
     */
    fun albums(createdAt: Long, random: (Int) -> ByteArray, folders: List<StarterFolder> = DEFAULT): List<Album> =
        folders.distinct().reversed().mapIndexed { i, s -> Album(ObjectId.random(random), s.folderName, createdAt + i, null, true) }.reversed()

    /** The starter [folder] is, by its name; null for any other folder. */
    fun of(folder: Album): StarterFolder? =
        if (!folder.forFiles) null else StarterFolder.entries.firstOrNull { it.folderName == folder.name }

    /**
     * Whether the tip "Start with your most private papers." has its place (P24.2): at least one starter folder there,
     * and every starter folder that is there empty.
     */
    fun startersEmpty(folders: List<FolderRow>): Boolean {
        val starters = folders.filter { of(it.folder) != null }
        return starters.isNotEmpty() && starters.all { it.count == 0 }
    }

    /** The chips on "New folder" that fill in the name. Money & tax and Work & study became starters in P24.2. */
    val IDEAS = listOf("Home & vehicle", "Receipts & warranties", "Travel", "Family papers")

    const val TIP_TITLE = "Start with your most private papers."
    const val TIP_BODY = "Scan an ID or a prescription into its folder. It never touches your gallery."
}
