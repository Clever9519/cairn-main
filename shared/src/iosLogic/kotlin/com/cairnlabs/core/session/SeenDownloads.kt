package com.cairnlabs.core.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.AppHost
import com.cairnlabs.core.engine.v2.UnlockedVaultV2
import com.cairnlabs.core.engine.v2.facesOn
import com.cairnlabs.core.engine.v2.photoSearchOn
import com.cairnlabs.core.engine.v2.speechOn
import com.cairnlabs.core.engine.v2.textReadingOn
import com.cairnlabs.core.smart.ModelDownload
import com.cairnlabs.core.smart.ModelList
import com.cairnlabs.core.smart.ModelPlatform
import com.cairnlabs.core.smart.SmartFeature
import com.cairnlabs.core.ui.FACES_TITLE
import com.cairnlabs.core.ui.FeatureProgress
import com.cairnlabs.core.ui.PHOTO_SEARCH_TITLE
import com.cairnlabs.core.ui.SPEECH_TITLE
import com.cairnlabs.core.ui.TEXT_READING_TITLE

/**
 * The one place where the iPhone's pages learn of a model download, and through which they stop one. The downloads are the
 * phone's, so an area is told only what is its own:
 * - as Android's `ownDownloads`: one that is not finished, for a feature that is off here, is plainly not downloaded;
 * - in a decoy also: a download it did not ask for in this unlock is not downloaded and cannot be stopped from here, and a
 *   model that is here counts only for a feature that is on. So nothing shows that another area uses Smart features.
 *   One it asked for waits, with no bytes and no share, until it is ready or has failed: part of it may have been on the
 *   phone before, which is another area's. **This is not yet what Owner wants there** (2026-12-29: a real download with
 *   real progress, as on a phone that never had it; a model that is already here is ready at once today). That needs a
 *   word kept in the decoy's own index, a change of the format, and waits for his answer.
 *   What is told is always the host's word for this area ([AppHost.modelDownload]); nothing is worked out from files here.
 *
 * One for each open vault ([of]), so what was asked for on one page is known on the next; the lock forgets it. Main thread.
 */
internal class SeenDownloads(
    private val host: AppHost,
    private val vault: UnlockedVaultV2,
    /** The host's word that a failed download had no room on this phone. */
    private val full: (SmartFeature) -> Boolean = { false },
    /** Asked each time: whether this area must not learn what others left on the phone. */
    private val decoy: () -> Boolean,
) {
    private val asked = HashSet<SmartFeature>()

    /** A download that already ran for another area changes nothing on the phone when it is asked for here. */
    private var version by mutableIntStateOf(0)

    fun of(feature: SmartFeature): ModelDownload {
        version
        val phone = host.modelDownload(feature)
        val on = isOn(feature)
        fun bare(state: ModelDownload.State) = ModelDownload(state, 0L, ModelList.bytes(feature, ModelPlatform.IOS))
        if (!decoy()) return if (on || phone.ready) phone else bare(ModelDownload.State.MISSING)
        return when {
            on && phone.ready -> phone
            on && feature in asked -> bare(if (phone.busy) ModelDownload.State.QUEUED else phone.state)
            else -> bare(ModelDownload.State.MISSING)
        }
    }

    /** Its download failed because this phone is full. */
    fun noRoom(feature: SmartFeature): Boolean = of(feature).state == ModelDownload.State.FAILED && full(feature)

    /** The same, of a feature by its name in [features]. */
    fun noRoomNamed(name: String): Boolean = BY_NAME[name]?.let(::noRoom) == true

    /** The owner asked for it here: before the host is told to download. */
    fun ask(feature: SmartFeature) {
        asked += feature
        version++
    }

    fun mayStop(feature: SmartFeature): Boolean = !decoy() || feature in asked

    fun stop(feature: SmartFeature) {
        if (mayStop(feature)) host.cancelModelDownload(feature)
    }

    fun isOn(feature: SmartFeature): Boolean = !vault.isLocked && when (feature) {
        SmartFeature.PHOTO_SEARCH -> vault.photoSearchOn
        SmartFeature.FACES -> vault.facesOn
        SmartFeature.TEXT_READING -> vault.textReadingOn
        SmartFeature.SPEECH -> vault.speechOn
    }

    /** Each feature that is on and how far it is, with its download as this area may see it. */
    fun features(): List<FeatureProgress> = com.cairnlabs.core.smartFeatures(host).map { f ->
        FeatureProgress(f.name, f.progress, BY_NAME[f.name]?.let(::of))
    }

    /** Bytes of models on this phone, as this area may know them: the host tells a decoy only of what it downloaded itself. */
    val bytesHere: Long get() = host.modelBytesOnPhone

    companion object {
        private val BY_NAME = mapOf(
            PHOTO_SEARCH_TITLE to SmartFeature.PHOTO_SEARCH,
            FACES_TITLE to SmartFeature.FACES,
            TEXT_READING_TITLE to SmartFeature.TEXT_READING,
            SPEECH_TITLE to SmartFeature.SPEECH,
        )

        private var open: SeenDownloads? = null

        /** [vault]'s own, until the lock. */
        fun of(host: AppHost, vault: UnlockedVaultV2, full: (SmartFeature) -> Boolean = { false }, decoy: () -> Boolean): SeenDownloads {
            open?.takeIf { it.vault === vault }?.let { return it }
            val made = SeenDownloads(host, vault, full, decoy)
            if (vault.isLocked) return made
            open = made
            var unlisten: () -> Unit = {}
            unlisten = host.addLockListener {
                unlisten()
                if (open === made) open = null
            }
            return made
        }
    }
}

/** [feature]'s switch in [vault]. */
internal fun AppHost.setSmart(vault: UnlockedVaultV2, feature: SmartFeature, on: Boolean, onDone: (Boolean) -> Unit) = when (feature) {
    SmartFeature.PHOTO_SEARCH -> setPhotoSearch(vault, on, onDone)
    SmartFeature.FACES -> setFaces(vault, on, onDone)
    SmartFeature.TEXT_READING -> setTextReading(vault, on, onDone)
    SmartFeature.SPEECH -> setSpeech(vault, on, onDone)
}
