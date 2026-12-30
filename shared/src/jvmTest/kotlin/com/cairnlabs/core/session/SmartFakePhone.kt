package com.cairnlabs.core.session

import com.cairnlabs.core.AppHost
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.smart.ModelDownload
import com.cairnlabs.core.smart.ModelList
import com.cairnlabs.core.smart.ModelPlatform
import com.cairnlabs.core.smart.SmartFeature
import com.cairnlabs.core.smart.face.PersonShown
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

/**
 * An [AppHost] over one real vault in memory: what the smart bridges ask of the phone is played here and written down in
 * [asked]; everything else is the interface's own default, and a call that has none fails the test.
 */
internal class SmartFakePhone(val vault: UnlockedVaultV2) {
    private val downloads = HashMap<SmartFeature, ModelDownload>()
    private val listeners = LinkedHashSet<() -> Unit>()
    val asked = mutableListOf<String>()
    var people: List<PersonShown>? = emptyList()
    var kept = true
    var free: Long? = 58_000_000_000L

    /** Answers of `smartSaved`, by kind; the vault's own while null. */
    var saved: Map<Long, Int>? = null

    var reading = false

    /** The open area is a decoy: the host counts for it only what it downloaded itself ([ownBytes]). */
    var decoy: () -> Boolean = { false }
    var ownBytes = 0L

    /** An answer held back until it is let go, as while the worker is busy. */
    var held: MutableList<() -> Unit>? = null

    val listening: Int get() = listeners.size

    fun set(f: SmartFeature, state: ModelDownload.State, done: Long = 0L) {
        downloads[f] = ModelDownload(state, done, bytes(f))
    }

    fun ready(f: SmartFeature) = set(f, ModelDownload.State.READY, bytes(f))

    fun lock() {
        vault.close()
        listeners.toList().forEach { it() }
    }

    private fun bytes(f: SmartFeature) = ModelList.bytes(f, ModelPlatform.IOS)

    private fun download(f: SmartFeature) = downloads[f] ?: ModelDownload(ModelDownload.State.MISSING, 0L, bytes(f))

    private fun later(answer: () -> Unit) {
        held?.add(answer) ?: answer()
    }

    @Suppress("UNCHECKED_CAST")
    private fun call(name: String, args: Array<Any?>, own: () -> Any?): Any? {
        fun feature() = args[0] as SmartFeature
        return when (name) {
            "addLockListener" -> {
                val l = args[0] as () -> Unit
                listeners += l
                val remove: () -> Unit = { listeners -= l }
                remove
            }
            "openVault" -> vault.takeIf { !it.isLocked }
            "getPhotoSearchAvailable", "getFacesAvailable", "getSpeechAvailable", "getColoursAvailable" -> true
            "modelDownload" -> download(feature())
            "getModelBytesOnPhone" -> if (decoy()) ownBytes else SmartFeature.entries.sumOf { download(it).doneBytes }
            "getFreeBytes" -> free
            "getSmartReading" -> reading
            "downloadModels" -> Unit.also {
                asked += "download ${feature()}"
                if (!download(feature()).ready) set(feature(), ModelDownload.State.DOWNLOADING, download(feature()).doneBytes)
            }
            "cancelModelDownload" -> Unit.also {
                asked += "stop ${feature()}"
                if (!download(feature()).ready) set(feature(), ModelDownload.State.MISSING, download(feature()).doneBytes)
            }
            "removeModel" -> Unit.also {
                asked += "remove ${feature()}"
                later {
                    downloads -= feature()
                    (args[1] as () -> Unit)()
                }
            }
            "removeModels" -> Unit.also {
                asked += "remove all"
                downloads.clear()
                (args[0] as () -> Unit)()
            }
            "people" -> later { (args[2] as (List<PersonShown>?) -> Unit)(people) }
            "smartSaved" -> saved?.let { (args[1] as (Map<Long, Int>) -> Unit)(it) } ?: own()
            "setSmartPlace" -> if (kept) own() else (args[3] as (Boolean) -> Unit)(false)
            "setPhotoSearch", "setFaces", "setSpeech" -> if (kept) own() else (args[2] as (Boolean) -> Unit)(false)
            else -> own()
        }
    }

    val host: AppHost = Proxy.newProxyInstance(AppHost::class.java.classLoader, arrayOf(AppHost::class.java)) { proxy, method, args ->
        val given = args ?: emptyArray()
        when (method.name) {
            "toString" -> "SmartFakePhone"
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === given[0]
            else -> call(method.name, given) {
                check(method.isDefault) { "${method.name} is not played here" }
                InvocationHandler.invokeDefault(proxy, method, *given)
            }
        }
    } as AppHost
}
