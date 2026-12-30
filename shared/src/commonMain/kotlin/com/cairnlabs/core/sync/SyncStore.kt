package com.cairnlabs.core.sync

import com.cairnlabs.core.format.ObjectId
import com.cairnlabs.core.io.RandomAccessSource

/**
 * A v2 backup set's folder (§26.1), as the sync engine sees it. Every name of
 * §26.1 is one file's name in the set's folder, slashes included: Drive
 * allows `/` in a name, so `d/<id>/log/<n>` needs no folders of its own, and
 * one listing shows the whole set.
 *
 * Every failure is a [com.cairnlabs.core.backup.set.DestinationException].
 * Not thread safe: one sync run uses one store.
 */
interface SyncStore {

    /** Every file in the set, name to size. A fresh listing each call. Creates the set's folder if it is missing. */
    fun list(): Map<String, Long>

    /** Whether [name] is there now, asked afresh: cheaper than a listing (P35.21). */
    fun isThere(name: String): Boolean = name in list()

    /**
     * The size of [name] as it is there now, or null: one question for one file, where [list] asks for the whole set (step 2, part A).
     * [readRange] and [fingerprint] then know the file without a listing. Makes no folder.
     */
    fun find(name: String): Long? = list()[name]

    /** The whole of [name]: for records, which are small. */
    fun read(name: String): ByteArray

    /** Bytes [from] to [toInclusive] of [name]: for pieces and the start of a head. */
    fun readRange(name: String, from: Long, toInclusive: Long): ByteArray

    /** Makes [bytes] the content of [name], creating it if missing, all at once: a reader sees the old file or the new one. */
    fun write(name: String, bytes: ByteArray)

    /** Uploads the piece [name] (written once, never rewritten, §26.1), listed only once whole. */
    fun upload(name: String, source: RandomAccessSource)

    /**
     * §26.14: Drive's own SHA-256 of [name], 64 lower-case hex digits, as the last [list], [find], [upload] or [write] told it; null
     * when Drive gave none, or [name] was in none of them. Opens no connection. Then the piece is downloaded and compared.
     */
    fun fingerprint(name: String): String? = null

    /** Which file [name] was at the last [list], [upload] or [write], for whoever has to know later whether it is still the same one. Null when that is not known. Opens no connection. */
    fun mark(name: String): FileMark? = null

    /** Removes [name]. Done also when it is already gone. */
    fun delete(name: String)
}

/** §26.7: a phone that was removed on another account came to this set while this phone wrote there: the owner is asked first. */
class AskedMeanwhile : Exception()

/**
 * §26.7: the phones of [removed], which were removed on another account, that the owner is asked about by [names], a listing: they are in the set, and nobody
 * removed them there. By the names alone, for a job without keys.
 */
fun askedAbout(names: Set<String>, removed: Set<ObjectId>): Set<ObjectId> {
    if (removed.isEmpty()) return emptySet()
    val here = names.mapNotNullTo(HashSet(), SyncNames::deviceFolder)
    val answered = names.mapNotNullTo(HashSet()) { (SyncNames.parse(it) as? SyncNames.Revoke)?.target }
    return removed.filterTo(HashSet()) { it in here && it !in answered }
}

/**
 * §26.7: [store] for a phone that knows of removals made on another account. The phones in [away] had nothing in the set when this phone looked; before a file
 * is sent, a record is written or anything is deleted, it looks again, and with one of them there now nothing more is written ([AskedMeanwhile]). It costs
 * nothing while [away] is empty. Between the look and the write are a few seconds at the most, or one file on its way.
 */
class UntilAsked(private val store: SyncStore, @kotlin.concurrent.Volatile var away: Set<ObjectId> = emptySet()) : SyncStore by store {
    /** For a job, which begins with a listing: nothing is read or written there while one of these phones [askedAbout] is in the set. */
    private var removed: Set<ObjectId> = emptySet()

    constructor(store: SyncStore, removed: Collection<ObjectId>) : this(store) { this.removed = removed.toSet() }

    override fun list(): Map<String, Long> {
        val names = store.list()
        if (removed.isEmpty()) return names
        if (askedAbout(names.keys, removed).isNotEmpty()) throw AskedMeanwhile()
        val here = names.keys.mapNotNullTo(HashSet(), SyncNames::deviceFolder)
        away = removed.filterTo(HashSet()) { it !in here }
        return names
    }

    private fun look() {
        for (id in away) if (store.isThere(SyncNames.info(id))) throw AskedMeanwhile()
    }

    override fun write(name: String, bytes: ByteArray) { look(); store.write(name, bytes) }
    override fun upload(name: String, source: RandomAccessSource) { look(); store.upload(name, source) }
    override fun delete(name: String) { look(); store.delete(name) }
}

/** Drive's own id of a file, and when it last changed there, as Drive writes it. Written anew under its name, a file keeps the one and not the other. */
class FileMark(val id: String, val modified: String)

/** The names of §26.1, and what a name in a set's listing is. */
object SyncNames {
    const val KEYS = "keys"
    const val HEAD = "head"

    private const val HEX_ID = "[0-9a-f]{32}"
    private val DEVICE_FILE = Regex("^d/($HEX_ID)/(info|snap|seen|revoked|words)$")
    private val LOG = Regex("^d/($HEX_ID)/log/([0-9a-f]{16})$")
    private val REVOKE = Regex("^d/($HEX_ID)/revoke/($HEX_ID)$")
    val PIECE = Regex("^($HEX_ID)\\.(blob|thumb)$")

    fun info(device: ObjectId) = "d/${device.toHex()}/info"
    fun snap(device: ObjectId) = "d/${device.toHex()}/snap"
    fun seen(device: ObjectId) = "d/${device.toHex()}/seen"
    fun revoked(device: ObjectId) = "d/${device.toHex()}/revoked"
    /** §27.7: the device's text shards on the set. */
    fun words(device: ObjectId) = "d/${device.toHex()}/words"
    fun log(device: ObjectId, n: Long): String {
        require(n >= 1) { "change numbers start at 1" }
        return "d/${device.toHex()}/log/${n.toULong().toString(16).padStart(16, '0')}"
    }
    fun revoke(by: ObjectId, target: ObjectId) = "d/${by.toHex()}/revoke/${target.toHex()}"
    fun blob(id: ObjectId) = id.toHex() + ".blob"
    fun thumb(id: ObjectId) = id.toHex() + ".thumb"

    private val DEVICE_FOLDER = Regex("^d/($HEX_ID)/.+$")

    /** The device in whose folder [name] is, whatever the file is, also one this version does not know (§26.9). */
    fun deviceFolder(name: String): ObjectId? = DEVICE_FOLDER.matchEntire(name)?.let { idOf(it.groupValues[1]) }

    /** What a listed name is. Anything else (a v1 `head.new`, a stray) reads as [Other]. */
    sealed interface Name
    data class Info(val device: ObjectId) : Name
    data class Snap(val device: ObjectId) : Name
    data class Seen(val device: ObjectId) : Name
    data class Revoked(val device: ObjectId) : Name
    data class Words(val device: ObjectId) : Name
    data class Log(val device: ObjectId, val n: Long) : Name
    data class Revoke(val by: ObjectId, val target: ObjectId) : Name
    data class Piece(val id: ObjectId, val thumb: Boolean) : Name
    data object Keys : Name
    data object Head : Name
    data object Other : Name

    fun parse(name: String): Name {
        if (name == KEYS) return Keys
        if (name == HEAD) return Head
        PIECE.matchEntire(name)?.let { return Piece(idOf(it.groupValues[1]), it.groupValues[2] == "thumb") }
        DEVICE_FILE.matchEntire(name)?.let {
            val d = idOf(it.groupValues[1])
            return when (it.groupValues[2]) {
                "info" -> Info(d)
                "snap" -> Snap(d)
                "seen" -> Seen(d)
                "words" -> Words(d)
                else -> Revoked(d)
            }
        }
        LOG.matchEntire(name)?.let {
            val n = it.groupValues[2].toULong(16)
            // n is a change number from 1; one with the top bit set is no number a writer makes.
            return if (n == 0uL || n > Long.MAX_VALUE.toULong()) Other else Log(idOf(it.groupValues[1]), n.toLong())
        }
        REVOKE.matchEntire(name)?.let { return Revoke(idOf(it.groupValues[1]), idOf(it.groupValues[2])) }
        return Other
    }

    private fun idOf(hex: String): ObjectId = ObjectId.of(ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() })
}
