@file:OptIn(ExperimentalSerializationApi::class)

package com.cairnlabs.core.format.v2

import com.cairnlabs.core.crypto.VaultCrypto
import com.cairnlabs.core.format.ObjectId
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber

/** One smart index shard as the index lists it (§27.1): an item container that is not an item. */
data class SmartShard(
    val id: ObjectId,
    /** Its placeholder in `thumbs/`, under an id of its own. */
    val thumbId: ObjectId,
    val kind: Long,
    val modelId: String,
    val part: Long,
    val itemCount: Long,
    /** §27.1 field 7: the size of its `files/` container in bytes, for a backup set's piece list (§27.7); 0 = not known. */
    val containerSize: Long = 0,
) {
    init {
        require(kind in 0..ItemV2.UINT32_MAX && part in 0..ItemV2.UINT32_MAX && itemCount in 0..ItemV2.UINT32_MAX) { "uint32 field out of range" }
        require(containerSize >= 0) { "container_size must not be negative" }
    }

    companion object {
        const val KIND_TEXT = 1L
        const val KIND_IMAGE_VECTORS = 2L
        /** §27.2.2: the share of each named colour in a photo. */
        const val KIND_COLOURS = 3L
        /** §27.2.4: what was said in a recording, in pieces with their times. */
        const val KIND_TRANSCRIPTS = 4L
        /** §27.2.5: the faces found in a photo, each with its box and its face vector. */
        const val KIND_FACES = 5L

        /** §27.7: the kinds a backup carries: each is cheap to keep and slow or impossible to make again from nothing. */
        val CARRIED: Set<Long> = setOf(KIND_TEXT, KIND_IMAGE_VECTORS, KIND_COLOURS, KIND_TRANSCRIPTS, KIND_FACES)
    }
}

/** `Smart` (§27.1, schema 9): this area's smart index shards and its switches. Holds no key. */
data class SmartState(
    val shards: List<SmartShard> = emptyList(),
    val memoriesOff: Boolean = false,
    /** The generation of the last commit that changed anything besides `smart`; 0 = the manifest's own. */
    val contentGeneration: Long = 0,
    /** Field 4 (§27.1): the owner turned on reading text in photos. Absent = off. */
    val textOn: Boolean = false,
    /** Field 5 (§27.1): the owner turned on finding colours in photos. Absent = off. */
    val coloursOn: Boolean = false,
    /** Field 6 (§27.1): the owner turned on photo search (what is in the photos). Absent = off. */
    val photoSearchOn: Boolean = false,
    /** Field 7 (§27.8): the categories the owner keeps, in order, once [categoriesChosen]; until then the app's own. */
    val categories: List<SmartCategory> = emptyList(),
    /** Field 8 (§27.8): the owner changed the categories, so [categories] is the list, even when empty. */
    val categoriesChosen: Boolean = false,
    /** Field 9 (§27.1): the owner turned on turning speech in recordings into text (§27.2.4). Absent = off. */
    val speechOn: Boolean = false,
    /** Field 10 (§27.1): the owner turned on grouping photos by face (§27.2.5). Absent = off. */
    val facesOn: Boolean = false,
    /** Field 11 (§27.9): the people the owner named or hid, each by a few of its faces. */
    val people: List<SmartPerson> = emptyList(),
    /**
     * Field 12 (§27.1): where People and Categories are not shown, one bit for each [SmartPlace]. Absent (0) = everywhere.
     * A bit this version does not know is kept as it is.
     */
    val hiddenPlaces: Long = 0,
) {
    init {
        require(contentGeneration >= 0) { "content_generation out of range" }
        require(hiddenPlaces in 0..ItemV2.UINT32_MAX) { "uint32 field out of range" }
    }

    val isEmpty: Boolean
        get() = shards.isEmpty() && !memoriesOff && contentGeneration == 0L && !textOn && !coloursOn && !photoSearchOn &&
            categories.isEmpty() && !categoriesChosen && !speechOn && !facesOn && people.isEmpty() && hiddenPlaces == 0L

    /** [categories] or [people] name an item (§27.8, §27.9), so a commit that takes an item out has to look at them. */
    val namesItems: Boolean get() = people.isNotEmpty() || categories.any { it.added.isNotEmpty() || it.removed.isNotEmpty() || it.thumb != null }

    /**
     * §27.3: [categories] and [people] with only the items that are [kept]. A person left with no face and no photo goes; a
     * category stays, whatever it loses. The shards are another matter ([SmartShard]).
     */
    fun namingOnly(kept: (ObjectId) -> Boolean): SmartState =
        if (!namesItems) this else copy(categories = categories.map { it.only(kept) }, people = people.mapNotNull { it.only(kept) })
}

/** Where People and Categories can be shown (§27.1 field 12, Owner 2026-12-27): its [bit] set in `hidden_places` hides it there. */
enum class SmartPlace(val bit: Long) {
    PEOPLE_IN_PHOTOS(1),
    PEOPLE_IN_SEARCH(2),
    CATEGORIES_IN_PHOTOS(4),
    CATEGORIES_IN_SEARCH(8),
}

/**
 * One person the owner named or hid (§27.9): its [name] (empty for one only hidden), and the faces that mark it
 * ([anchors]): a group of faces worked out on the phone takes this person when it holds one of them.
 */
data class SmartPerson(
    val name: String,
    val anchors: List<FaceAnchor>,
    val hidden: Boolean = false,
    /** Field 4: faces the owner said are not this person ("Not Anna"). None is in [anchors]. */
    val notFaces: List<FaceAnchor> = emptyList(),
    /** Field 5: photos and videos the owner added to this person whole, for one where no face was found. Newest first. */
    val also: List<ObjectId> = emptyList(),
    /** Field 6: the photo or video the owner chose to show for this person; null: the app's own choice. It keeps nobody by itself. */
    val thumb: ObjectId? = null,
) {
    /** With only the items that are [kept]; null when no face and no photo is left. */
    fun only(kept: (ObjectId) -> Boolean): SmartPerson? {
        if (anchors.all { kept(it.itemId) } && notFaces.all { kept(it.itemId) } && also.all(kept) && (thumb == null || kept(thumb))) return this
        return copy(anchors = anchors.filter { kept(it.itemId) }, notFaces = notFaces.filter { kept(it.itemId) }, also = also.filter(kept), thumb = thumb?.takeIf(kept))
            .takeIf { it.anchors.isNotEmpty() || it.also.isNotEmpty() }
    }
}

/** One face that marks a person (§27.9): the [face]th face (from 0) in [itemId]'s face data (§27.2.5). */
data class FaceAnchor(val itemId: ObjectId, val face: Int)

/** §27.9: the people's limits. A reader drops what breaks one. */
object SmartPeople {
    const val MAX = 200
    const val MAX_NAME = 40
    const val MAX_ANCHORS = 20
    /** As §27.2.5: a photo's data holds at most this many faces, so an anchor's face is below it. */
    const val MAX_FACES = 20

    /**
     * [p] as a reader keeps it, or null: a name over [MAX_NAME], over [MAX_ANCHORS] anchors, no face and no photo left, or
     * neither named nor hidden. Its corrections never cost the person: a bad one is dropped, and each list keeps its first
     * [SmartCorrections.MAX].
     */
    fun clean(p: SmartPerson): SmartPerson? {
        if (p.name.length > MAX_NAME || p.anchors.size > MAX_ANCHORS) return null
        if (p.name.isBlank() && !p.hidden) return null
        val anchors = p.anchors.filter { it.face in 0 until MAX_FACES }.distinct()
        val also = p.also.distinct().take(SmartCorrections.MAX)
        if (anchors.isEmpty() && also.isEmpty()) return null
        val mine = anchors.toHashSet()
        return p.copy(
            anchors = anchors,
            notFaces = p.notFaces.filter { it.face in 0 until MAX_FACES && it !in mine }.distinct().take(SmartCorrections.MAX),
            also = also,
        )
    }

    fun cleanAll(list: List<SmartPerson>): List<SmartPerson> = list.mapNotNull(::clean).take(MAX)
}

/**
 * One category of the Categories album (§27.8): its [name] as shown, and the words photo search matches it by
 * ([words], several separated by a new line; empty: the name).
 */
data class SmartCategory(
    val name: String,
    val words: String = "",
    /** Field 3: photos the owner put in by hand, newest first; shown before those the app finds. */
    val added: List<ObjectId> = emptyList(),
    /** Field 4: photos the owner took out ("Not in Dogs"); never shown in it. None is in [added]. */
    val removed: List<ObjectId> = emptyList(),
    /** Field 5: the photo or video the owner chose to show for this category; null: the app's own choice. */
    val thumb: ObjectId? = null,
) {
    /** The phrasings matched, at least one. */
    val phrasings: List<String> get() = words.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf(name.trim()) }

    /** With only the items that are [kept]. */
    fun only(kept: (ObjectId) -> Boolean): SmartCategory =
        if (added.all(kept) && removed.all(kept) && (thumb == null || kept(thumb))) this
        else copy(added = added.filter(kept), removed = removed.filter(kept), thumb = thumb?.takeIf(kept))

    /** With what the owner did by hand in [now], the vault's category of the same name: a page's own list may be older. */
    fun withChoicesOf(now: SmartCategory): SmartCategory = copy(added = now.added, removed = now.removed, thumb = now.thumb)

    /** Its corrections as a reader keeps them: each id once, one in both lists in [added] only, the first [SmartCorrections.MAX] of each. */
    fun cleanLists(): SmartCategory {
        if (added.isEmpty() && removed.isEmpty()) return this
        val into = added.distinct().take(SmartCorrections.MAX)
        val inside = into.toHashSet()
        return copy(added = into, removed = removed.filter { it !in inside }.distinct().take(SmartCorrections.MAX))
    }
}

/** What the owner corrects by hand in a category or a person (§27.8, §27.9; Owner 2026-12-26, "Approve corrections"). */
object SmartCorrections {
    /** At most this many ids in each of `Category.added`, `Category.removed`, `Person.not_faces` and `Person.also`. */
    const val MAX = 500
}

/** What one shard says of one item. [data] is empty when the model looked and found nothing. */
class SmartEntry(val itemId: ObjectId, val data: ByteArray)

/** A shard's plaintext (§27.2). [close] zero-fills every entry. */
class SmartShardBody(val kind: Long, val modelId: String, val part: Long, val entries: List<SmartEntry>) : AutoCloseable {
    override fun close() = entries.forEach { VaultCrypto.wipe(it.data) }
}

/** The bytes of a shard's plaintext: the mark, then `ShardBody` (§27.2). */
object SmartShardCodec {
    /** Over this many bytes of plaintext a shard is refused unread. */
    const val MAX_BYTES = 4_194_304

    /** A writer starts a new part once one has reached this many. */
    const val FULL_BYTES = 1_048_576

    /** The most one item's data may take. */
    const val MAX_ENTRY_BYTES = 65_536

    private val MARK = "\u0068\u0069\u0064\u0065\u006f\u0075\u0074\u002f\u0073\u006d\u0061\u0072\u0074\u002f\u0031".encodeToByteArray() + byteArrayOf(0)
    private val protoBuf = ProtoBuf { encodeDefaults = false }

    @Serializable
    private class WireEntry(@ProtoNumber(1) val itemId: ByteArray? = null, @ProtoNumber(2) val data: ByteArray? = null)

    @Serializable
    private class WireBody(
        @ProtoNumber(1) val kind: Long = 0,
        @ProtoNumber(2) val modelId: String = "",
        @ProtoNumber(3) val part: Long = 0,
        @ProtoNumber(4) val entries: List<WireEntry> = emptyList(),
    )

    /** What [entry] adds to a body, at most: its id, its data and their field headers. */
    fun sizeOf(entry: SmartEntry): Int = entry.data.size + ENTRY_OVERHEAD

    private const val ENTRY_OVERHEAD = 32

    /** The caller wipes the result. */
    fun encode(body: SmartShardBody): ByteArray {
        require(body.entries.all { it.data.size <= MAX_ENTRY_BYTES }) { "an entry is at most 65,536 bytes" }
        val message = protoBuf.encodeToByteArray(
            WireBody.serializer(),
            WireBody(body.kind, body.modelId, body.part, body.entries.map { e -> WireEntry(e.itemId.toByteArray(), e.data.takeIf { it.isNotEmpty() }) }),
        )
        try {
            require(MARK.size + message.size <= MAX_BYTES) { "a shard is at most 4 MiB" }
            return MARK + message
        } finally {
            VaultCrypto.wipe(message)
        }
    }

    fun hasMark(bytes: ByteArray): Boolean = bytes.size >= MARK.size && MARK.indices.all { bytes[it] == MARK[it] }

    /** Null for anything that is not a whole shard body (§27.2). [bytes] stays the caller's to wipe; the entries are copies. */
    fun decode(bytes: ByteArray): SmartShardBody? {
        if (bytes.size > MAX_BYTES || !hasMark(bytes)) return null
        val message = bytes.copyOfRange(MARK.size, bytes.size)
        val wire = try {
            protoBuf.decodeFromByteArray(WireBody.serializer(), message)
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        } catch (_: IndexOutOfBoundsException) {
            return null
        } finally {
            VaultCrypto.wipe(message)
        }
        val seen = HashSet<ObjectId>()
        val entries = wire.entries.map { w ->
            val id = w.itemId?.takeIf { it.size == ObjectId.BYTES }?.let(ObjectId::of)
            val data = w.data ?: ByteArray(0)
            if (id == null || !seen.add(id) || data.size > MAX_ENTRY_BYTES) null else SmartEntry(id, data)
        }
        if (entries.any { it == null }) {
            wire.entries.forEach { it.data?.let(VaultCrypto::wipe) }
            return null
        }
        return SmartShardBody(wire.kind, wire.modelId, wire.part, entries.filterNotNull())
    }

    /** [decode], and the body is the one [shard] lists. Null for a bad shard (§27.2). */
    fun decode(bytes: ByteArray, shard: SmartShard): SmartShardBody? {
        val body = decode(bytes) ?: return null
        if (body.kind == shard.kind && body.modelId == shard.modelId && body.part == shard.part && body.entries.size.toLong() == shard.itemCount) return body
        body.close()
        return null
    }
}

/**
 * §27.7: a `Smart` as the body of a Drive device's `words` record (§26.4 kind 6): text reading's switch and the text
 * shards that device keeps on the set, in the manifest's own wire form.
 */
object SmartWords {
    private val protoBuf = ProtoBuf { encodeDefaults = false }

    fun encode(s: SmartState?): ByteArray =
        protoBuf.encodeToByteArray(SmartWire.State.serializer(), SmartWire.state(s ?: SmartState()))

    /** Null when it does not decode; a bad shard is dropped as §27.1 says. Never throws. */
    fun decode(bytes: ByteArray): SmartState? = try {
        SmartWire.stateOf(protoBuf.decodeFromByteArray(SmartWire.State.serializer(), bytes), Long.MAX_VALUE, emptySet()) ?: SmartState()
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IndexOutOfBoundsException) {
        null
    }
}

/** `Smart` on the wire (§27.1), inside the manifest. */
internal object SmartWire {
    @Serializable
    class Shard(
        @ProtoNumber(1) val id: ByteArray? = null,
        @ProtoNumber(2) val kind: Long = 0,
        @ProtoNumber(3) val modelId: String = "",
        @ProtoNumber(4) val part: Long = 0,
        @ProtoNumber(5) val itemCount: Long = 0,
        @ProtoNumber(6) val thumbId: ByteArray? = null,
        @ProtoNumber(7) val containerSize: Long = 0,
    )

    @Serializable
    class Category(
        @ProtoNumber(1) val name: String = "",
        @ProtoNumber(2) val words: String = "",
        @ProtoNumber(3) val added: List<ByteArray> = emptyList(),
        @ProtoNumber(4) val removed: List<ByteArray> = emptyList(),
        @ProtoNumber(5) val thumb: ByteArray? = null,
    )

    @Serializable
    class State(
        @ProtoNumber(1) val shards: List<Shard> = emptyList(),
        @ProtoNumber(2) val memoriesOff: Boolean = false,
        @ProtoNumber(3) val contentGeneration: Long = 0,
        @ProtoNumber(4) val textOn: Boolean = false,
        @ProtoNumber(5) val coloursOn: Boolean = false,
        @ProtoNumber(6) val photoSearchOn: Boolean = false,
        @ProtoNumber(7) val categories: List<Category> = emptyList(),
        @ProtoNumber(8) val categoriesChosen: Boolean = false,
        @ProtoNumber(9) val speechOn: Boolean = false,
        @ProtoNumber(10) val facesOn: Boolean = false,
        @ProtoNumber(11) val people: List<Person> = emptyList(),
        @ProtoNumber(12) val hiddenPlaces: Long = 0,
    )

    @Serializable
    class Person(
        @ProtoNumber(1) val name: String = "",
        @ProtoNumber(2) val anchors: List<Anchor> = emptyList(),
        @ProtoNumber(3) val hidden: Boolean = false,
        @ProtoNumber(4) val notFaces: List<Anchor> = emptyList(),
        @ProtoNumber(5) val also: List<ByteArray> = emptyList(),
        @ProtoNumber(6) val thumb: ByteArray? = null,
    )

    @Serializable
    class Anchor(
        @ProtoNumber(1) val itemId: ByteArray? = null,
        @ProtoNumber(2) val face: Long = 0,
    )

    fun state(s: SmartState) = State(
        s.shards.map { Shard(it.id.toByteArray(), it.kind, it.modelId, it.part, it.itemCount, it.thumbId.toByteArray(), it.containerSize) },
        s.memoriesOff,
        s.contentGeneration,
        s.textOn,
        s.coloursOn,
        s.photoSearchOn,
        s.categories.map { c -> Category(c.name, c.words, c.added.map { it.toByteArray() }, c.removed.map { it.toByteArray() }, c.thumb?.toByteArray()) },
        s.categoriesChosen,
        s.speechOn,
        s.facesOn,
        s.people.map { p -> Person(p.name, p.anchors.map(::anchor), p.hidden, p.notFaces.map(::anchor), p.also.map { it.toByteArray() }, p.thumb?.toByteArray()) },
        s.hiddenPlaces,
    )

    private fun anchor(a: FaceAnchor) = Anchor(a.itemId.toByteArray(), a.face.toLong())

    /** Never throws: a bad entry is dropped (§27.1). [taken] is every id the rest of the index uses for a container. */
    fun stateOf(w: State, generation: Long, taken: Set<ObjectId>): SmartState? {
        val ids = HashSet<ObjectId>()
        fun id(b: ByteArray?) = b?.takeIf { it.size == ObjectId.BYTES }?.let(ObjectId::of)
        val shards = w.shards.mapNotNull { s ->
            val id = id(s.id) ?: return@mapNotNull null
            val thumb = id(s.thumbId) ?: return@mapNotNull null
            if (id in taken || thumb in taken || id in ids || thumb in ids || id == thumb) return@mapNotNull null
            val shard = try {
                SmartShard(id, thumb, s.kind, s.modelId, s.part, s.itemCount, s.containerSize.coerceAtLeast(0))
            } catch (_: IllegalArgumentException) {
                return@mapNotNull null
            }
            ids += id
            ids += thumb
            shard
        }
        return SmartState(shards, w.memoriesOff, w.contentGeneration.takeIf { it in 1 until generation } ?: 0, w.textOn, w.coloursOn, w.photoSearchOn,
            w.categories.filter { it.name.isNotBlank() && it.name.length <= SmartCategories.MAX_NAME && it.words.length <= SmartCategories.MAX_WORDS }
                .take(SmartCategories.MAX).map { c -> SmartCategory(c.name, c.words, c.added.mapNotNull(::id), c.removed.mapNotNull(::id), id(c.thumb)).cleanLists() },
            w.categoriesChosen,
            w.speechOn,
            w.facesOn,
            SmartPeople.cleanAll(w.people.mapNotNull { p ->
                // An anchor without a 16-byte id or with a face out of range is dropped; then the person's limits (§27.9).
                if (p.anchors.size > SmartPeople.MAX_ANCHORS) return@mapNotNull null
                fun faces(list: List<Anchor>) = list.mapNotNull { a -> id(a.itemId)?.takeIf { a.face in 0 until SmartPeople.MAX_FACES }?.let { FaceAnchor(it, a.face.toInt()) } }
                SmartPerson(p.name, faces(p.anchors), p.hidden, faces(p.notFaces), p.also.mapNotNull(::id), id(p.thumb))
            }),
            w.hiddenPlaces.takeIf { it in 0..ItemV2.UINT32_MAX } ?: 0,
        ).takeIf { !it.isEmpty }
    }
}

/** §27.8: the Categories album's limits and the app's own categories. */
object SmartCategories {
    const val MAX = 40
    const val MAX_NAME = 40
    const val MAX_WORDS = 400

    /** A few to start with (Owner 2026-12-24: "we don't want n number of categories"). People means a person is in it. */
    val DEFAULTS = listOf(
        SmartCategory("People", "person\npeople\nselfie"),
        SmartCategory("Pets", "dog\ncat\npet"),
        SmartCategory("Food", "food\nmeal"),
        SmartCategory("Nature", "nature\nbeach\nmountains\nlandscape"),
        SmartCategory("Documents", "document\nreceipt\nid card"),
        SmartCategory("Screenshots", "screenshot of a phone screen\nscreenshot"),
    )

    /** Offered to add with a tap. */
    val SUGGESTIONS = listOf(
        SmartCategory("Beach", "beach\nsea"), SmartCategory("Mountains", "mountains"), SmartCategory("Cars", "car"),
        SmartCategory("Flowers", "flowers"), SmartCategory("Sunsets", "sunset"), SmartCategory("Night", "night sky\ncity at night"),
        SmartCategory("Babies", "baby"), SmartCategory("Selfies", "selfie"), SmartCategory("Buildings", "building\narchitecture"),
        SmartCategory("Snow", "snow"), SmartCategory("Art", "painting\ndrawing"), SmartCategory("Cakes", "cake\nbirthday cake"),
        SmartCategory("Trees", "trees\nforest"), SmartCategory("Water", "lake\nriver\nwaterfall"), SmartCategory("Books", "book"),
    )

    /** What the album shows for [smart]: the owner's list once chosen, else the app's own. */
    fun of(smart: SmartState?): List<SmartCategory> = if (smart?.categoriesChosen == true) smart.categories else DEFAULTS
}
