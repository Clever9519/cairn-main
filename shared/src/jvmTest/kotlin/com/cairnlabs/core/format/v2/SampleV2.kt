package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.Argon2idParameters
import com.cairnlabs.core.crypto.HardwareSecret
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.crypto.MemorySink
import com.cairnlabs.core.crypto.MemorySource
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.crypto.SecretBytes
import com.cairnlabs.core.crypto.UnlockPath
import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.Album
import com.cairnlabs.core.format.Commit
import com.cairnlabs.core.format.NotePayload
import com.cairnlabs.core.format.NotePayloadCodec
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.SampleVaultSchema4
import com.cairnlabs.core.format.VaultStateRecord
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Builds every file under `testvectors/v2/` (docs/VAULT_FORMAT.md §12, v2
 * §22) from fixed seeds. The consumption order is testvectors/v2/README.md's.
 *
 * **Only the sealed boxes are not reproducible** ([nonReproducible]): libsodium
 * draws `crypto_box_seal`'s ephemeral key itself. Every other byte comes from
 * the seeded streams, so the test regenerates and compares everything else.
 */
internal object SampleV2 {

    const val RANDOM_SEED = "\u0070\u0072\u0069\u0076\u0061\u0074\u0065\u002d\u0076\u0061\u0075\u006c\u0074/testvectors/v2/rng"
    const val CONTENT_SEED = "\u0070\u0072\u0069\u0076\u0061\u0074\u0065\u002d\u0076\u0061\u0075\u006c\u0074/testvectors/v2/dat"
    const val BIG_SEED = "\u0070\u0072\u0069\u0076\u0061\u0074\u0065\u002d\u0076\u0061\u0075\u006c\u0074/testvectors/v2/big"
    const val SET_SEED = "\u0070\u0072\u0069\u0076\u0061\u0074\u0065\u002d\u0076\u0061\u0075\u006c\u0074/testvectors/v2/set"

    /** The test "Keystore": HMAC-SHA256 under this key stands for the hardware key (v1 §3.3). */
    val KEYSTORE_KEY = ByteArray(32) { (0xA0 + it).toByte() }

    const val OWNER_PIN = "2580"
    const val DECOY_PIN = "1379"
    const val DURESS_PIN = "4646"

    const val ALBUM_NAME = "Été 🌅 2026"

    /** P20.4 (schema 7): a folder of the Files tab, holding the lease. Its id is fixed, not drawn, so no other byte moves. */
    const val FOLDER_NAME = "Papers"
    val FOLDER_ID: ObjectId = ObjectId.of(ByteArray(16) { (0xF0 + it).toByte() })
    const val GENERATION_OWNER = 4L
    const val GENERATION_OWNER_BACKUP = 3L
    const val GENERATION_DECOY = 2L
    const val BACKUP_CREATED_AT = 1_763_280_000_000L
    const val SHARE_CREATED_AT = 1_763_290_000_000L
    const val SET_CREATED_AT = 1_763_300_000_000L
    const val SET_GENERATION = 1L
    const val BIG_ITEMS = 2_300

    val FLOOR = Argon2idParameters.FLOOR

    class Generated(
        val files: Map<String, ByteArray>,
        val nonReproducible: Set<String>,
        val facts: Map<String, String>,
    )

    class Stream(seed: String, total: Int) {
        private val bytes = VaultCrypto.randomBytesDeterministic(total, seed.encodeToByteArray().also { check(it.size == 32) })
        private var position = 0
        fun next(n: Int): ByteArray {
            check(position + n <= bytes.size) { "seeded stream exhausted" }
            return bytes.copyOfRange(position, position + n).also { position += n }
        }
    }

    /** HMAC-SHA256 under [KEYSTORE_KEY]: what the Keystore computes, with a key we can print. */
    object TestKeystore : HardwareSecret {
        override val securityLevel = com.cairnlabs.core.crypto.HardwareSecurityLevel.SOFTWARE
        override fun compute(input: ByteArray): SecretBytes =
            SecretBytes.adopt(Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(KEYSTORE_KEY, "HmacSHA256")); doFinal(input) })
    }

    fun unlockKey(pin: String, header: HeaderV2): SecretBytes = UnlockPath.deriveUnlockKey(
        pin.encodeToByteArray(), header.vaultId, header.unlockSalt,
        header.unlockParameters.opsLimit, header.unlockParameters.memLimit, TestKeystore,
    )

    fun inboxPair(vmk: SecretBytes): VaultCrypto.BoxKeyPair {
        val seed = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.INBOX_SEED)
        try {
            return VaultCrypto.boxSeedKeypair(seed)
        } finally {
            seed.close()
        }
    }

    fun hex(b: ByteArray) = b.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    /** One item to build: its content, its thumbnail's (empty = a placeholder), and its index entry. */
    private class Spec(val name: String, val content: ByteArray, val thumb: ByteArray, val entry: (Long) -> ItemV2)

    fun generate(): Generated {
        VaultCrypto.initialize()
        val r = Stream(RANDOM_SEED, 1 shl 23)
        val c = Stream(CONTENT_SEED, 1 shl 20)
        val files = linkedMapOf<String, ByteArray>()
        val sealedBoxes = mutableSetOf<String>()
        val facts = linkedMapOf<String, String>()

        // ---- 1. Identifiers, areas, master keys, phrases --------------------
        val vaultId = r.next(16)
        val unlockSalt = r.next(16)
        val recoverySalt = r.next(16)
        val owner = (r.next(1)[0].toInt() and 0xFF) % 3
        val decoy = (0 until 3).first { it != owner }
        val spare = (0 until 3).first { it != owner && it != decoy }
        val ownerVmk = SecretBytes.adopt(r.next(32))
        val decoyVmk = SecretBytes.adopt(r.next(32))
        val ownerPhrase = RecoveryPhrase.fromEntropy(r.next(16))
        val decoyPhrase = RecoveryPhrase.fromEntropy(r.next(16))
        facts += mapOf(
            "vault_id" to hex(vaultId), "owner_area" to "$owner", "decoy_area" to "$decoy", "spare_area" to "$spare",
            "owner_phrase" to ownerPhrase.words().joinToString(" "), "decoy_phrase" to decoyPhrase.words().joinToString(" "),
        )

        val ids = (0 until 11).map { ObjectId.of(r.next(16)) to ObjectId.of(r.next(16)) }
        val (photoA, photoB, video, note, recording, pdf, folded, pending, decoyPhoto, inboxOwn, inboxDecoy) = ids.toTypedArray().let { Eleven(it) }
        val albumId = ObjectId.of(r.next(16))

        // ---- 2. Contents --------------------------------------------------------
        val photoABytes = c.next(40_000); val photoAThumb = c.next(3_000)
        val photoBBytes = c.next(65_536); val photoBThumb = c.next(2_000)
        val videoBytes = c.next(200_000); val videoThumb = c.next(5_000)
        val notePayload = NotePayload(
            kind = 3, title = "Day one", body = "Moved in today. The lease is attached, and the photo of the meter.",
            journalDay = 20_406, editedAt = 1_763_100_000_000,
        )
        val noteBytes = NotePayloadCodec.encode(notePayload)
        val recordingBytes = c.next(30_000)
        val pdfBytes = SampleVaultSchema4.PDF
        val foldedBytes = c.next(70_000); val foldedThumb = c.next(2_500)
        val pendingBytes = c.next(10_000); val pendingThumb = c.next(1_500)
        val decoyBytes = c.next(50_000); val decoyThumb = c.next(2_000)
        val inboxOwnBytes = c.next(20_000); val inboxOwnThumb = c.next(1_000)
        val inboxDecoyBytes = c.next(15_000); val inboxDecoyThumb = c.next(900)
        val ownerCamera = c.next(20)
        val decoyCamera = c.next(20)

        fun sha(b: ByteArray) = VaultCrypto.sha256(b)
        val ownerSpecs = listOf(
            Spec("photo-a", photoABytes, photoAThumb) { _ ->
                ItemV2(photoA.first, photoA.second, ItemV2.MEDIA_PHOTO, "image/jpeg", 40_000, 1_700_000_000_000, 1_763_000_000_000,
                    4032, 3024, albumIds = listOf(albumId), favourite = true, captureSha256 = sha(photoABytes), source = ItemV2.SOURCE_IMPORT)
            },
            Spec("photo-b", photoBBytes, photoBThumb) { _ ->
                ItemV2(photoB.first, photoB.second, ItemV2.MEDIA_PHOTO, "image/heic", 65_536, -86_400_000, 1_763_000_100_000,
                    3024, 4032, modifiedOnImport = true, deletedAt = 1_763_250_000_000, source = ItemV2.SOURCE_PHONE_CAMERA)
            },
            Spec("video", videoBytes, videoThumb) { _ ->
                ItemV2(video.first, video.second, ItemV2.MEDIA_VIDEO, "video/mp4", 200_000, 1_750_000_000_000, 1_763_000_200_000,
                    1920, 1080, 4_000, albumIds = listOf(albumId), caption = "Sunset, from the pier", source = ItemV2.SOURCE_VAULT_CAMERA)
            },
            Spec("note", noteBytes, ByteArray(0)) { _ ->
                ItemV2(note.first, note.second, ItemV2.MEDIA_NOTE, NotePayloadCodec.MIME_TYPE, noteBytes.size.toLong(),
                    1_763_100_000_000, 1_763_100_000_000, title = notePayload.title, preview = notePayload.preview(), noteKind = 3,
                    journalDay = 20_406, linkedIds = listOf(photoA.first, pdf.first), deleteAfter = 1_900_000_000_000)
            },
            Spec("recording", recordingBytes, ByteArray(0)) { _ ->
                ItemV2(recording.first, recording.second, ItemV2.MEDIA_AUDIO, "audio/aac", 30_000, 1_763_110_000_000,
                    1_763_110_000_000, durationMs = 30_000, title = "Interview", marksMs = listOf(1_500, 12_000, 29_000),
                    source = ItemV2.SOURCE_RECORDER)
            },
            Spec("lease", pdfBytes, ByteArray(0)) { _ ->
                ItemV2(pdf.first, pdf.second, ItemV2.MEDIA_FILE, "application/pdf", pdfBytes.size.toLong(), 1_763_120_000_000,
                    1_763_120_000_000, originalName = "Lease – 2026.pdf", pageCount = 1, source = ItemV2.SOURCE_IMPORT,
                    albumIds = listOf(FOLDER_ID))
            },
            Spec("folded", foldedBytes, foldedThumb) { _ ->
                ItemV2(folded.first, folded.second, ItemV2.MEDIA_PHOTO, "image/jpeg", 70_000, 1_763_130_000_000,
                    1_763_140_000_000, 1600, 1200, captureSha256 = sha(foldedBytes), source = ItemV2.SOURCE_VAULT_CAMERA)
            },
        )

        // ---- 3. Header: every slot in index order --------------------------------
        val unlockFor = mutableMapOf<String, SecretBytes>()
        val probe = HeaderV2(vaultId, unlockSalt, recoverySalt, FLOOR, FLOOR, ByteArray(2048))
        for (pin in listOf(OWNER_PIN, DECOY_PIN, DURESS_PIN)) unlockFor[pin] = unlockKey(pin, probe)
        val ownerRecovery = ownerPhrase.deriveRecoveryKey(recoverySalt, FLOOR)
        val decoyRecovery = decoyPhrase.deriveRecoveryKey(recoverySalt, FLOOR)
        fun copy(k: SecretBytes) = SecretBytes.adopt(k.copyToUnmanagedByteArray())
        val table = ByteArray(2048)
        for (i in 0 until 16) {
            val place = SlotTable.placeOf(i)
            val slot = when {
                place == null || place.first == spare -> SlotsV2.random(r::next)
                place.first == owner && place.second == SlotRole.UNLOCK ->
                    SlotsV2.sealA(unlockFor.getValue(OWNER_PIN), SlotPayload(copy(ownerVmk), owner, false), V2.slotAd(vaultId, i, unlockSalt, FLOOR.opsLimit, FLOOR.memLimit), r::next)
                place.first == owner && place.second == SlotRole.RECOVERY ->
                    SlotsV2.sealA(ownerRecovery, SlotPayload(copy(ownerVmk), owner, false), V2.slotAd(vaultId, i, recoverySalt, FLOOR.opsLimit, FLOOR.memLimit), r::next)
                place.first == decoy && place.second == SlotRole.UNLOCK ->
                    SlotsV2.sealA(unlockFor.getValue(DECOY_PIN), SlotPayload(copy(decoyVmk), decoy, false), V2.slotAd(vaultId, i, unlockSalt, FLOOR.opsLimit, FLOOR.memLimit), r::next)
                place.first == decoy && place.second == SlotRole.RECOVERY ->
                    SlotsV2.sealA(decoyRecovery, SlotPayload(copy(decoyVmk), decoy, false), V2.slotAd(vaultId, i, recoverySalt, FLOOR.opsLimit, FLOOR.memLimit), r::next)
                place.first == decoy && place.second == SlotRole.DURESS ->
                    SlotsV2.sealA(unlockFor.getValue(DURESS_PIN), SlotPayload(copy(decoyVmk), decoy, true), V2.slotAd(vaultId, i, unlockSalt, FLOOR.opsLimit, FLOOR.memLimit), r::next)
                else -> SlotsV2.random(r::next) // the owner's duress place: no duress secret opens the owner's vault
            }
            slot.copyInto(table, i * 128)
        }
        unlockFor.values.forEach { it.close() }
        ownerRecovery.close()
        decoyRecovery.close()
        val header = HeaderV2(vaultId, unlockSalt, recoverySalt, FLOOR, FLOOR, table)
        files["vault/vault.hdr"] = header.encode()

        // ---- 4. Backup slots ---------------------------------------------------
        val ownerBackupSlot = BackupV2.makeBackupSlot(ownerPhrase, ownerVmk, owner, FLOOR.opsLimit, FLOOR.memLimit, r::next)
        val decoyBackupSlot = BackupV2.makeBackupSlot(decoyPhrase, decoyVmk, decoy, FLOOR.opsLimit, FLOOR.memLimit, r::next)

        // ---- 5. Containers --------------------------------------------------------
        val ownerPair = inboxPair(ownerVmk)
        val decoyPair = inboxPair(decoyVmk)
        files["vault/inbox.pub"] = ownerPair.publicKey // the owner's vault was unlocked last (§16.1)
        facts["owner_inbox_pk"] = hex(ownerPair.publicKey)
        facts["decoy_inbox_pk"] = hex(decoyPair.publicKey)

        fun container(kind: ItemKind, area: Int, id: ObjectId, sealer: KeyRegionSealer, data: ByteArray, keep: MutableList<SecretBytes>? = null): ByteArray {
            val sink = MemorySink()
            // To record pending_fold's keys the generator draws the content key itself, through the same stream.
            val drawn = mutableListOf<ByteArray>()
            val w = ContainerV2Writer(sink, kind, ContainerContext.Vault(vaultId, area), id.toByteArray(), sealer) { n ->
                r.next(n).also { if (drawn.isEmpty()) drawn += it.copyOf() }
            }
            w.write(data)
            w.finish()
            keep?.add(SecretBytes.adopt(drawn.single()))
            return sink.toByteArray()
        }
        fun ownerWrapped(kind: ItemKind) = KeyRegionSealer.Wrapped(VaultCrypto.deriveSubKey(ownerVmk, kind.wrappingSubKey))
        fun decoyWrapped(kind: ItemKind) = KeyRegionSealer.Wrapped(VaultCrypto.deriveSubKey(decoyVmk, kind.wrappingSubKey))

        val ownerBlob = ownerWrapped(ItemKind.BLOB)
        val ownerThumb = ownerWrapped(ItemKind.THUMBNAIL)
        val onDisk = linkedMapOf<String, ByteArray>()
        for ((s, ids2) in ownerSpecs.zip(listOf(photoA, photoB, video, note, recording, pdf, folded))) {
            onDisk["files/${ids2.first.toHex()}.blob"] = container(ItemKind.BLOB, owner, ids2.first, ownerBlob, s.content)
            onDisk["thumbs/${ids2.second.toHex()}.thumb"] = container(ItemKind.THUMBNAIL, owner, ids2.second, ownerThumb, s.thumb)
        }
        // The capture cut short: sealed to the decoy's key (taken while the decoy was open last), named in the
        // owner's index with pending_fold, its containers still in inbox/ (§16.4, W-2).
        val foldKeys = mutableListOf<SecretBytes>()
        val pendingMeta = InboxMeta(ItemV2.MEDIA_PHOTO, ItemV2.SOURCE_VAULT_CAMERA, 1_763_150_000_000, 800, 600, 0, pending.second, sha(pendingBytes), "image/jpeg", "")
        val pendingThumbFile = container(ItemKind.THUMBNAIL, owner, pending.second, KeyRegionSealer.Inbox(decoyPair.publicKey, null), pendingThumb, foldKeys)
        val pendingBlobFile = container(ItemKind.BLOB, owner, pending.first, KeyRegionSealer.Inbox(decoyPair.publicKey, pendingMeta), pendingBytes, foldKeys)
        onDisk["inbox/${pending.second.toHex()}.thumb"] = pendingThumbFile
        onDisk["inbox/${pending.first.toHex()}.blob"] = pendingBlobFile
        // The decoy's own photo.
        onDisk["files/${decoyPhoto.first.toHex()}.blob"] = container(ItemKind.BLOB, decoy, decoyPhoto.first, decoyWrapped(ItemKind.BLOB), decoyBytes)
        onDisk["thumbs/${decoyPhoto.second.toHex()}.thumb"] = container(ItemKind.THUMBNAIL, decoy, decoyPhoto.second, decoyWrapped(ItemKind.THUMBNAIL), decoyThumb)
        // A capture taken after the owner's last unlock: sealed to the owner's key, not folded yet.
        val ownMeta = InboxMeta(ItemV2.MEDIA_PHOTO, ItemV2.SOURCE_VAULT_CAMERA, 1_763_160_000_000, 640, 480, 0, inboxOwn.second, sha(inboxOwnBytes), "image/jpeg", "")
        onDisk["inbox/${inboxOwn.second.toHex()}.thumb"] = container(ItemKind.THUMBNAIL, owner, inboxOwn.second, KeyRegionSealer.Inbox(ownerPair.publicKey, null), inboxOwnThumb)
        onDisk["inbox/${inboxOwn.first.toHex()}.blob"] = container(ItemKind.BLOB, owner, inboxOwn.first, KeyRegionSealer.Inbox(ownerPair.publicKey, ownMeta), inboxOwnBytes)
        // A file shared in while locked, sealed to the decoy's key: the parent folds it into itself (§16.4 step 1).
        val decoyInMeta = InboxMeta(ItemV2.MEDIA_FILE, ItemV2.SOURCE_SHARE_IN, 1_763_140_500_000, 0, 0, 0, inboxDecoy.second, sha(inboxDecoyBytes), "text/plain", "Notes from the call.txt")
        onDisk["inbox/${inboxDecoy.second.toHex()}.thumb"] = container(ItemKind.THUMBNAIL, decoy, inboxDecoy.second, KeyRegionSealer.Inbox(decoyPair.publicKey, null), inboxDecoyThumb)
        onDisk["inbox/${inboxDecoy.first.toHex()}.blob"] = container(ItemKind.BLOB, decoy, inboxDecoy.first, KeyRegionSealer.Inbox(decoyPair.publicKey, decoyInMeta), inboxDecoyBytes)
        for (p in onDisk.keys) if (p.startsWith("inbox/")) sealedBoxes += "vault/$p"
        for ((p, b) in onDisk) files["vault/$p"] = b

        // ---- 6. Indexes, anchors, attempts ------------------------------------
        val pendingFold = foldKeys[1].copyToUnmanagedByteArray() + VaultCrypto.u64(10_000) +
            foldKeys[0].copyToUnmanagedByteArray() + VaultCrypto.u64(1_500)
        foldKeys.forEach { it.close() }
        val pendingEntry = ItemV2(pending.first, pending.second, ItemV2.MEDIA_PHOTO, "image/jpeg", 10_000, 1_763_150_000_000,
            1_763_170_000_000, 800, 600, captureSha256 = sha(pendingBytes), source = ItemV2.SOURCE_VAULT_CAMERA,
            pendingFold = SecretBytes.adopt(pendingFold))
        val album = Album(albumId, ALBUM_NAME, 1_763_000_300_000, video.first)
        val folder = Album(FOLDER_ID, FOLDER_NAME, 1_763_000_400_000, null, forFiles = true)
        fun ownerManifest(generation: Long, withPending: Boolean, withChildren: Boolean, withWords: Boolean = true) = ManifestV2(
            generation = generation,
            items = ownerSpecs.map { it.entry(0) } + if (withPending) listOf(pendingEntry) else emptyList(),
            albums = listOf(album, folder),
            areaSettings = AreaSettings(ownerCamera, gallerySort = 1, galleryFilter = 0, backupReminderDays = 30),
            children = if (withChildren) listOf(ChildArea(decoy, copy(decoyVmk), duressSet = true, state = ChildArea.STATE_IN_USE)) else emptyList(),
            lastBackupAt = BACKUP_CREATED_AT,
            freeAreas = emptyList(),
            backupSlot = ownerBackupSlot,
            // P19.1 (schema 6): the owner's 12 words kept in the index, saved.
            recoveryEntropy = if (withWords) ownerPhrase.entropyForIndex() else null,
        )
        val decoyManifest = ManifestV2(
            generation = GENERATION_DECOY,
            items = listOf(ItemV2(decoyPhoto.first, decoyPhoto.second, ItemV2.MEDIA_PHOTO, "image/jpeg", 50_000, 1_762_900_000_000,
                1_763_050_000_000, 1200, 900, source = ItemV2.SOURCE_IMPORT)),
            areaSettings = AreaSettings(decoyCamera),
            freeAreas = listOf(spare),
            backupSlot = decoyBackupSlot,
            // P19.1 (schema 6): the decoy's words kept, and skipped at setup (field 17 set).
            recoveryEntropy = decoyPhrase.entropyForIndex(), wordsNotSaved = true,
        )
        val ownerOnDisk = ownerManifest(GENERATION_OWNER, withPending = true, withChildren = true)
        val ownerIndexKey = VaultCrypto.deriveSubKey(ownerVmk, VaultCrypto.SubKey.INDEX)
        val decoyIndexKey = VaultCrypto.deriveSubKey(decoyVmk, VaultCrypto.SubKey.INDEX)
        val ownerRecord = IndexFileV2.sealRecord(ownerOnDisk, owner, ownerIndexKey, vaultId, r::next)
        val decoyRecord = IndexFileV2.sealRecord(decoyManifest, decoy, decoyIndexKey, vaultId, r::next)
        files["vault/index"] = IndexFileV2.writeMany(null, mapOf(owner to ownerRecord, decoy to decoyRecord), random = r::next)
        files["owner-manifest.json"] = json(ownerOnDisk).encodeToByteArray()
        files["decoy-manifest.json"] = json(decoyManifest).encodeToByteArray()

        fun anchor(area: Int, generation: Long, record: SealedIndexRecord, vmk: SecretBytes): ByteArray {
            val k = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.STATE)
            try {
                val commit = Commit(generation, AnchorV2.indexHash(record), AnchorV2.headerHash(header, area))
                return AnchorV2.sealRecord(VaultStateRecord(commit, null), area, k, vaultId, r::next)
            } finally {
                k.close()
            }
        }
        val anchors = mapOf(owner to anchor(owner, GENERATION_OWNER, ownerRecord, ownerVmk), decoy to anchor(decoy, GENERATION_DECOY, decoyRecord, decoyVmk))
        files["vault/vault.state"] = AnchorV2.write(null, anchors, r::next)
        files["vault/vault.attempts"] = AttemptsV2.encode(0)

        // ---- 7. Backups: the owner's (the main vault) and the decoy's -------------
        fun backup(area: Int, vmk: SecretBytes, manifest: ManifestV2, slot: BackupSlotRecord, key: SecretBytes, containers: List<Pair<Int, ByteArray>>): ByteArray {
            val record = IndexFileV2.sealRecord(manifest, area, key, vaultId, r::next)
            val info = VaultCrypto.deriveSubKey(vmk, VaultCrypto.SubKey.BACKUP_INFO)
            val sink = MemorySink()
            try {
                val w = BackupV2Writer(sink, slot, info, vaultId, BACKUP_CREATED_AT, manifest.items.size, record, r::next)
                for ((type, bytes) in containers) w.section(type, MemorySource(bytes))
                w.finish()
            } finally {
                info.close()
            }
            return sink.toByteArray()
        }
        // A backup carries no `children` (§17) and is made only when nothing is mid-fold.
        // P19.1 (§15.3): a backup's index never holds the words.
        val ownerForBackup = ownerManifest(GENERATION_OWNER_BACKUP, withPending = false, withChildren = false, withWords = false)
        files["backup/sample.vault"] = backup(owner, ownerVmk, ownerForBackup, ownerBackupSlot, ownerIndexKey,
            ownerForBackup.items.flatMap { listOf(Sections.TYPE_BLOB to onDisk.getValue("files/${it.id.toHex()}.blob"), Sections.TYPE_THUMBNAIL to onDisk.getValue("thumbs/${it.thumbId.toHex()}.thumb")) })
        files["backup/manifest.json"] = json(ownerForBackup).encodeToByteArray()
        files["decoy-backup/sample.vault"] = backup(decoy, decoyVmk, decoyManifest, decoyBackupSlot, decoyIndexKey,
            decoyManifest.items.flatMap { listOf(Sections.TYPE_BLOB to onDisk.getValue("files/${it.id.toHex()}.blob"), Sections.TYPE_THUMBNAIL to onDisk.getValue("thumbs/${it.thumbId.toHex()}.thumb")) })

        // Expected plaintexts, shared by the vault directory and both backups.
        val expected = linkedMapOf(
            "photo-a.bin" to photoABytes, "photo-a.thumb.bin" to photoAThumb, "photo-b.bin" to photoBBytes,
            "photo-b.thumb.bin" to photoBThumb, "video.bin" to videoBytes, "video.thumb.bin" to videoThumb,
            "note.bin" to noteBytes, "recording.bin" to recordingBytes, "lease.pdf" to pdfBytes,
            "folded.bin" to foldedBytes, "folded.thumb.bin" to foldedThumb, "pending.bin" to pendingBytes,
            "pending.thumb.bin" to pendingThumb, "decoy-photo.bin" to decoyBytes, "decoy-photo.thumb.bin" to decoyThumb,
            "inbox-own.bin" to inboxOwnBytes, "inbox-own.thumb.bin" to inboxOwnThumb, "inbox-decoy.bin" to inboxDecoyBytes,
            "inbox-decoy.thumb.bin" to inboxDecoyThumb,
        )
        for ((n, b) in expected) files["expected/$n"] = b

        // ---- 8. A share file: photo A and the lease ------------------------------
        val shareId = r.next(16)
        val shareSalt = r.next(16)
        val sharePhrase = RecoveryPhrase.fromEntropy(r.next(16))
        val shareKey = SecretBytes.adopt(r.next(32))
        val shareA = ObjectId.of(r.next(16)) to ObjectId.of(r.next(16))
        val shareL = ObjectId.of(r.next(16)) to ObjectId.of(r.next(16))
        facts["share_phrase"] = sharePhrase.words().joinToString(" ")
        facts["share_id"] = hex(shareId)
        val sfk = VaultCrypto.deriveShareSubKey(shareKey, VaultCrypto.ShareSubKey.FILE)
        val stk = VaultCrypto.deriveShareSubKey(shareKey, VaultCrypto.ShareSubKey.THUMB)
        fun shareContainer(kind: ItemKind, id: ObjectId, key: SecretBytes, data: ByteArray): ByteArray {
            val sink = MemorySink()
            ContainerV2Writer(sink, kind, ContainerContext.Share(shareId), id.toByteArray(), KeyRegionSealer.Wrapped(key), r::next).apply { write(data); finish() }
            return sink.toByteArray()
        }
        val shareContainers = listOf(
            Sections.TYPE_BLOB to shareContainer(ItemKind.BLOB, shareA.first, sfk, photoABytes),
            Sections.TYPE_THUMBNAIL to shareContainer(ItemKind.THUMBNAIL, shareA.second, stk, photoAThumb),
            Sections.TYPE_BLOB to shareContainer(ItemKind.BLOB, shareL.first, sfk, pdfBytes),
            Sections.TYPE_THUMBNAIL to shareContainer(ItemKind.THUMBNAIL, shareL.second, stk, ByteArray(0)),
        )
        val shareIndex = ShareIndex(
            SHARE_CREATED_AT,
            listOf(
                ItemV2(shareA.first, shareA.second, ItemV2.MEDIA_PHOTO, "image/jpeg", 40_000, 1_700_000_000_000, 0, 4032, 3024),
                ItemV2(shareL.first, shareL.second, ItemV2.MEDIA_FILE, "application/pdf", pdfBytes.size.toLong(), 1_763_120_000_000, 0,
                    originalName = "Lease – 2026.pdf", pageCount = 1),
            ),
            albumName = "For the landlord",
        )
        val slotKey = sharePhrase.deriveRecoveryKey(shareSalt, FLOOR)
        val shareSink = MemorySink()
        ShareFileV1Writer(shareSink, shareSalt, FLOOR.opsLimit, FLOOR.memLimit, shareId, slotKey, shareKey, shareIndex, r::next).apply {
            for ((t, b) in shareContainers) section(t, MemorySource(b))
            finish()
        }
        files["share/sample.vshare"] = shareSink.toByteArray()
        listOf(slotKey, sfk, stk, shareKey).forEach { it.close() }

        // ---- 9. An index above the minimum record (its own seed) -----------------
        val big = Stream(BIG_SEED, 1 shl 22)
        val bigVaultId = big.next(16)
        val bigVmk = SecretBytes.adopt(big.next(32))
        facts["big_vault_id"] = hex(bigVaultId)
        facts["big_vmk"] = bigVmk.use { hex(it) }
        val bigItems = List(BIG_ITEMS) { n ->
            val id = ObjectId.of(VaultCrypto.hash(bigVaultId + VaultCrypto.u32(n.toLong())).copyOf(16))
            val th = ObjectId.of(VaultCrypto.hash(bigVaultId + VaultCrypto.u32(n.toLong() + 1_000_000)).copyOf(16))
            ItemV2(id, th, ItemV2.MEDIA_NOTE, NotePayloadCodec.MIME_TYPE, 300, 1_763_000_000_000 + n, 1_763_000_000_000 + n,
                title = "Note $n", preview = "Entry $n: " + "the quick brown fox jumps over the lazy dog ".repeat(4).take(180), noteKind = 1)
        }
        val bigKey = VaultCrypto.deriveSubKey(bigVmk, VaultCrypto.SubKey.INDEX)
        val bigRecord = IndexFileV2.sealRecord(ManifestV2(1, bigItems), 1, bigKey, bigVaultId, big::next)
        files["large-index/index"] = IndexFileV2.write(null, 1, bigRecord, random = big::next)
        facts["big_needed"] = "${bigRecord.size}"
        listOf(bigKey, bigVmk).forEach { it.close() }

        // ---- 10. Padmé ---------------------------------------------------------
        val lengths = listOf(0L, 1, 300, 65_535, 65_536, 65_537, 131_072, 131_073, 180_000, 480_000, 1_048_576, 1_048_577,
            3_000_000, 200_000_000, 2_000_000_000, 2_147_483_648, 4_294_967_297)
        files["padme.txt"] = ("# true_length padded_item_length padme(true_length)\n" +
            lengths.joinToString("") { "$it ${V2.paddedItemLength(it)} ${V2.padme(it)}\n" }).encodeToByteArray()

        // ---- 11. The owner's backup set (§24; its own seed) ---------------------
        // The same backup as section 7 (ownerForBackup, no children), as a head plus the containers as pieces.
        val set = Stream(SET_SEED, 1 shl 20)
        val setId = set.next(16)
        facts["set_id"] = hex(setId)
        val setFolder = "backupset/${BackupSetV1.folderName(setId)}"
        val setInfoKey = VaultCrypto.deriveSubKey(ownerVmk, VaultCrypto.SubKey.BACKUP_INFO)
        try {
            // writeHead seals the index itself (children left out), drawing as sealRecord did here before.
            files["$setFolder/${BackupSetV1.HEAD}"] = BackupSetV1.writeHead(ownerForBackup, owner, ownerIndexKey, setInfoKey,
                vaultId, setId, SET_GENERATION, SET_CREATED_AT, set::next)
        } finally {
            setInfoKey.close()
        }
        for (item in ownerForBackup.items) {
            files["$setFolder/${BackupSetV1.pieceName(item.id, ItemKind.BLOB)}"] = onDisk.getValue("files/${item.id.toHex()}.blob")
            files["$setFolder/${BackupSetV1.pieceName(item.thumbId, ItemKind.THUMBNAIL)}"] = onDisk.getValue("thumbs/${item.thumbId.toHex()}.thumb")
        }
        files["backupset/manifest.json"] = json(ownerForBackup).encodeToByteArray()

        // ---- Done ---------------------------------------------------------------
        listOf(ownerIndexKey, decoyIndexKey, ownerBlob.wrappingKey, ownerThumb.wrappingKey).forEach { it.close() }
        ownerPair.close(); decoyPair.close()
        ownerOnDisk.close(); ownerForBackup.close(); decoyManifest.close()
        ownerVmk.close(); decoyVmk.close()
        ownerPhrase.close(); decoyPhrase.close(); sharePhrase.close()
        return Generated(files, sealedBoxes, facts)
    }

    private class Eleven(val a: Array<Pair<ObjectId, ObjectId>>) {
        operator fun component1() = a[0]; operator fun component2() = a[1]; operator fun component3() = a[2]
        operator fun component4() = a[3]; operator fun component5() = a[4]; operator fun component6() = a[5]
        operator fun component7() = a[6]; operator fun component8() = a[7]; operator fun component9() = a[8]
        operator fun component10() = a[9]; operator fun component11() = a[10]
    }

    /**
     * An area's decoded index as JSON, with the spec's field names (§10.3),
     * every field written, ids and byte fields in lowercase hex, absent ones null.
     * Key material (children's VMKs, `pending_fold`) is printed too: these are
     * test keys, and another implementation must decode them byte for byte.
     */
    fun json(m: ManifestV2): String {
        fun s(v: String) = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
        fun h(v: ByteArray?) = v?.let { s(hex(it)) } ?: "null"
        fun ids(v: List<ObjectId>) = "[" + v.joinToString(", ") { s(it.toHex()) } + "]"
        val items = m.items.joinToString(",\n") { i ->
            """    {
      "id": ${s(i.id.toHex())}, "thumb_id": ${s(i.thumbId.toHex())},
      "media_type": ${i.mediaType}, "mime_type": ${s(i.mimeType)}, "plaintext_size": ${i.plaintextSize},
      "created_at": ${i.createdAt}, "added_at": ${i.addedAt},
      "width": ${i.width}, "height": ${i.height}, "duration_ms": ${i.durationMs},
      "album_ids": ${ids(i.albumIds)}, "modified_on_import": ${i.modifiedOnImport},
      "deleted_at": ${i.deletedAt}, "favourite": ${i.favourite}, "caption": ${s(i.caption)},
      "original_name": ${s(i.originalName)}, "capture_sha256": ${h(i.captureSha256)},
      "delete_after": ${i.deleteAfter}, "linked_ids": ${ids(i.linkedIds)}, "marks_ms": ${i.marksMs},
      "title": ${s(i.title)}, "preview": ${s(i.preview)}, "note_kind": ${i.noteKind}, "journal_day": ${i.journalDay},
      "source": ${i.source}, "page_count": ${i.pageCount}, "pending_fold": ${h(i.pendingFold?.copyToUnmanagedByteArray())}
    }"""
        }
        val albums = m.albums.joinToString(",\n") { a ->
            """    { "id": ${s(a.id.toHex())}, "name": ${s(a.name)}, "created_at": ${a.createdAt}, "cover_item_id": ${a.coverItemId?.let { s(it.toHex()) } ?: "null"}, "for_files": ${a.forFiles} }"""
        }
        val settings = m.areaSettings?.let {
            """{ "camera": ${h(it.camera)}, "gallery_sort": ${it.gallerySort}, "gallery_filter": ${it.galleryFilter}, "backup_reminder_days": ${it.backupReminderDays} }"""
        } ?: "null"
        val children = m.children.joinToString(", ") {
            """{ "area": ${it.area}, "vmk": ${h(it.vmk.copyToUnmanagedByteArray())}, "duress_set": ${it.duressSet}, "state": ${it.state} }"""
        }
        val slot = m.backupSlot?.let {
            """{ "salt": ${h(it.salt)}, "opslimit": ${it.opsLimit}, "memlimit": ${it.memLimit}, "slot": ${h(it.slot)} }"""
        } ?: "null"
        return """{
  "schema_version": ${m.schemaVersion},
  "generation": ${m.generation},
  "items": [
$items
  ],
  "albums": [
$albums
  ],
  "area_settings": $settings,
  "children": [$children],
  "last_backup_at": ${m.lastBackupAt},
  "erase_pending": ${m.erasePending},
  "free_areas": ${m.freeAreas},
  "fingerprint_slot_hash": ${h(m.fingerprintSlotHash)},
  "backup_slot": $slot,
  "duress_spent": ${m.duressSpent},
  "recovery_entropy": ${h(m.recoveryEntropy?.copyToUnmanagedByteArray())},
  "words_not_saved": ${m.wordsNotSaved}
}
"""
    }
}
