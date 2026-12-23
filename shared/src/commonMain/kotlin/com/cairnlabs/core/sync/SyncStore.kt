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

    /** The whole of [name]: for records, which are small. */
    fun read(name: String): ByteArray

    /** Bytes [from] to [toInclusive] of [name]: for pieces and the start of a head. */
    fun readRange(name: String, from: Long, toInclusive: Long): ByteArray

    /** Makes [bytes] the content of [name], creating it if missing, all at once: a reader sees the old file or the new one. */
    fun write(name: String, bytes: ByteArray)

    /** Uploads the piece [name] (written once, never rewritten, §26.1), listed only once whole. */
    fun upload(name: String, source: RandomAccessSource)

    /** Removes [name]. Done also when it is already gone. */
    fun delete(name: String)
}

/** The names of §26.1, and what a name in a set's listing is. */
object SyncNames {
    const val KEYS = "keys"
    const val HEAD = "head"

    private const val HEX_ID = "[0-9a-f]{32}"
    private val DEVICE_FILE = Regex("^d/($HEX_ID)/(info|snap|seen|revoked)$")
    private val LOG = Regex("^d/($HEX_ID)/log/([0-9a-f]{16})$")
    private val REVOKE = Regex("^d/($HEX_ID)/revoke/($HEX_ID)$")
    val PIECE = Regex("^($HEX_ID)\\.(blob|thumb)$")

    fun info(device: ObjectId) = "d/${device.toHex()}/info"
    fun snap(device: ObjectId) = "d/${device.toHex()}/snap"
    fun seen(device: ObjectId) = "d/${device.toHex()}/seen"
    fun revoked(device: ObjectId) = "d/${device.toHex()}/revoked"
    fun log(device: ObjectId, n: Long): String {
        require(n >= 1) { "change numbers start at 1" }
        return "d/${device.toHex()}/log/${n.toULong().toString(16).padStart(16, '0')}"
    }
    fun revoke(by: ObjectId, target: ObjectId) = "d/${by.toHex()}/revoke/${target.toHex()}"
    fun blob(id: ObjectId) = id.toHex() + ".blob"
    fun thumb(id: ObjectId) = id.toHex() + ".thumb"

    /** What a listed name is. Anything else (a v1 `head.new`, a stray) reads as [Other]. */
    sealed interface Name
    data class Info(val device: ObjectId) : Name
    data class Snap(val device: ObjectId) : Name
    data class Seen(val device: ObjectId) : Name
    data class Revoked(val device: ObjectId) : Name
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
