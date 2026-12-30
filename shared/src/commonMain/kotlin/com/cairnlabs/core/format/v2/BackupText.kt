package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.io.ByteSink
import com.cairnlabs.core.io.RandomAccessSource

/*
 * §27.7 (Owner 2026-12-24: "saves it for backups as well"): a backup file (§15) carries the words read from photos, so
 * a restore does not read every photo again. Only text: its switch and its shards. A backup set (§24) carries none.
 */

/** Whether text reading is on: `text_on` alone (§27.7), since text shards stay while it is off (Owner 2026-12-26). */
val SmartState?.textReadingOn: Boolean get() = this != null && textOn

/**
 * The `smart` a backup keeps (§27.7): each carried kind that is on, its switch and its shards ([SmartShard.CARRIED]:
 * text, colours, image vectors, transcripts and faces, with the people named), nothing else. Null: none.
 */
fun SmartState?.textForBackup(): SmartState? {
    if (this == null) return null
    val text = textReadingOn
    val kept = shards.filter {
        (it.kind == SmartShard.KIND_TEXT && text) || (it.kind == SmartShard.KIND_COLOURS && coloursOn) ||
            (it.kind == SmartShard.KIND_IMAGE_VECTORS && photoSearchOn) || (it.kind == SmartShard.KIND_TRANSCRIPTS && speechOn) ||
            (it.kind == SmartShard.KIND_FACES && facesOn)
    }
    // §27.9 (Owner 2026-12-25, "Yes, save in backups"): the faces and the people named go with the switch, and only with it.
    // §27.8 (2026-12-26): the categories go whatever the switch says, as before; what was corrected in them, with photo search.
    return SmartState(
        shards = kept, textOn = text, coloursOn = coloursOn, photoSearchOn = photoSearchOn,
        categories = if (photoSearchOn) categories else categories.map { SmartCategory(it.name, it.words) }, categoriesChosen = categoriesChosen, speechOn = speechOn,
        facesOn = facesOn, people = if (facesOn) people else emptyList(),
    ).takeIf { !it.isEmpty }
}

/** §27.7: a carried kind is on in this `smart` (a backup's), so a restore has something to take. */
val SmartState?.carriesSmart: Boolean get() = this != null && (textReadingOn || coloursOn || photoSearchOn || categoriesChosen || speechOn || facesOn)

/** A shard's body from an opened container, or null when it is not the shard [shard] lists. The caller closes it. */
internal fun readSmartBody(reader: ContainerV2Reader, shard: SmartShard): SmartShardBody? {
    if (reader.trueLength > SmartShardCodec.MAX_BYTES) return null
    val plain = ByteArray(reader.trueLength.toInt())
    try {
        var at = 0
        reader.readAll(ByteSink { b, offset, length -> b.copyInto(plain, at, offset, offset + length); at += length })
        if (at != plain.size) return null
        return SmartShardCodec.decode(plain, shard)
    } finally {
        VaultCrypto.wipe(plain)
    }
}

/**
 * §27.7: the text shards [manifest] lists, each with its type 3 section, in the index's order. Empty when they do not
 * match (a count or a container's own id): the words are left out, never the backup.
 */
internal fun matchShards(source: RandomAccessSource, manifest: ManifestV2, all: List<Sections.Found>): List<Pair<SmartShard, Sections.Found>> {
    val listed = manifest.smart?.shards.orEmpty().filter { it.kind in SmartShard.CARRIED }
    val found = all.filter { it.type == Sections.TYPE_SMART }
    if (listed.size != found.size) return emptyList()
    val id = ByteArray(16)
    for ((shard, f) in listed.zip(found)) {
        if (f.length < ContainerV2.HEADER_BYTES) return emptyList()
        source.readFully(f.offset + ContainerV2.OFFSET_ITEM_ID, id, 0, 16)
        if (!id.contentEquals(shard.id.toByteArray())) return emptyList()
    }
    return listed.zip(found)
}
