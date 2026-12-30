package com.cairnlabs.core.backup.auto

import com.cairnlabs.core.backup.set.BackupSetStore
import com.cairnlabs.core.backup.set.BackupSets
import com.cairnlabs.core.crypto.ItemKind
import com.cairnlabs.core.engine.v2.NewItemV2
import com.cairnlabs.core.engine.v2.TestVaultsV2
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.format.v2.BackupHold
import com.cairnlabs.core.format.v2.ContainerV2
import com.cairnlabs.core.format.v2.DriveCopy
import com.cairnlabs.core.format.v2.HeldItem
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.ManifestV2
import com.cairnlabs.core.io.MemoryFileSystem
import com.cairnlabs.core.io.VaultFileSystem
import com.cairnlabs.core.sync.SyncNames

/** A disk that counts what is asked of it, and refuses while [closed]: for what may not touch it on the main thread. */
internal class AskedDisk(val under: MemoryFileSystem = MemoryFileSystem()) : VaultFileSystem by under {
    var lists = 0
    var questions = 0
    var closed = false

    fun startCounting() { lists = 0; questions = 0 }
    private fun ask() = check(!closed) { "the disk was asked on the main thread" }

    override fun exists(path: String): Boolean { ask(); questions++; return under.exists(path) }
    override fun list(path: String): List<String> { ask(); lists++; return under.list(path) }
    override fun size(path: String): Long { ask(); questions++; return under.size(path) }
    override fun isDirectory(path: String): Boolean { ask(); return under.isDirectory(path) }
    override fun readBytes(path: String): ByteArray { ask(); return under.readBytes(path) }
    override fun openRead(path: String) = ask().let { under.openRead(path) }
}

/**
 * A vault whose items can be sent to "only in a backup" by hand, for the tests of docs/PLAN_CLOUD_3.md: the list of §8.4 is written and the file taken away, as a free
 * or a restore leaves them. Drive backup is on unless a test turns it off. No Drive is behind it.
 */
internal class CloudVault(val disk: AskedDisk = AskedDisk()) {
    var ms = 1_765_000_000_000L
    val now = { ms }
    val noBackup = AskedDisk()
    val states = AutoBackupStateStore(noBackup)
    val sets = BackupSets(BackupSetStore(noBackup), clock = now, folderNow = { states.read().folder?.treeUri }, driveNow = { states.read().drive?.deleting == false })
    var vault: UnlockedVaultV2 = TestVaultsV2.create(disk)
        private set
    val setId: ObjectId = ObjectId.random()
    private var seeds = 1

    init {
        sets.afterUnlock(vault)
        sets.startSet(vault)
        driveOn()
    }

    fun driveOn() { states.update { it.copy(drive = DriveDestinationState(ACCOUNT, qualityAsked = true)) } }
    fun backupOff() { states.update { it.copy(drive = null, folder = null) } }

    fun reopen(secret: ByteArray = TestVaultsV2.pin): UnlockedVaultV2 {
        if (!vault.isLocked) vault.lock()
        sets.locked(vault)
        vault = TestVaultsV2.open(disk, secret)
        sets.afterUnlock(vault)
        return vault
    }

    /** [size] is the plain one. Each is newer than the last. */
    fun add(kind: Long = ItemV2.MEDIA_PHOTO, size: Int = 500, name: String = "", caption: String = ""): ItemV2 {
        ms += 60_000
        val new = if (kind == ItemV2.MEDIA_NOTE) TestVaultsV2.note() else NewItemV2(
            kind, if (kind == ItemV2.MEDIA_FILE) "application/pdf" else "image/jpeg", createdAt = ms, addedAt = ms, width = 40, height = 30, originalName = name,
        )
        val item = vault.addItem(new, TestVaultsV2.source(TestVaultsV2.content(size, seeds++)), TestVaultsV2.content(90))
        if (caption.isNotEmpty()) vault.setCaption(item.id, caption)
        return vault.manifest.items.single { it.id == item.id }
    }

    fun save(change: (ManifestV2) -> ManifestV2) = vault.change { vault.commitIndex(change(vault.manifest).copy(generation = vault.manifest.generation + 1), recordSync = false) }

    /** Lists [items] as only in a backup. Their files stay unless [gone]. */
    fun send(vararg items: ItemV2, kind: Long = BackupHold.DRIVE, place: String = if (kind == BackupHold.DRIVE) ACCOUNT else TREE, copy: DriveCopy? = null, gone: Boolean = true) {
        save { m ->
            val mine = m.backupOnly.firstOrNull { it.kind == kind && it.place == place }
            val ids = items.map { it.id }.toSet()
            val hold = BackupHold(kind, setId, place, mine?.items.orEmpty().filter { it.id !in ids } + items.map { HeldItem(it.id, copy) })
            m.copy(backupOnly = m.backupOnly.filter { it !== mine } + hold)
        }
        if (gone) items.forEach { disk.under.delete(path(it.id)) }
    }

    /** Its file is here again, and it is off the list. */
    fun bringBack(item: ItemV2) {
        disk.under.writeDurably(path(item.id), byteArrayOf(1))
        save { m -> m.copy(backupOnly = m.backupOnly.map { h -> BackupHold(h.kind, h.setId, h.place, h.items.filter { it.id != item.id }) }.filter { it.items.isNotEmpty() }) }
    }

    fun path(id: ObjectId) = "vault/files/${SyncNames.blob(id)}"

    fun whereabouts(on: Boolean = true) = Whereabouts(vault, sets, states, worker = { it() }, main = { it() }, on = on)

    companion object {
        const val ACCOUNT = "a@example.com"
        const val TREE = "content://tree/1"

        fun sealed(plain: Long) = ContainerV2.containerSize(ItemKind.BLOB, plain)
    }
}
