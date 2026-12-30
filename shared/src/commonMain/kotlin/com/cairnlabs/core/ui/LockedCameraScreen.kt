package com.cairnlabs.core.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.camera.CameraModel
import com.cairnlabs.core.camera.LockedSession
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.pressScale
import com.cairnlabs.core.ui.theme.tabular
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberMotion
import com.cairnlabs.core.ui.ember.EmberPrimaryPill
import com.cairnlabs.core.ui.ember.EmberSecondaryPill
import com.cairnlabs.core.ui.ember.EmberTintCircle
import com.cairnlabs.core.ui.ember.emberPress
import com.cairnlabs.core.ui.ember.emberUi

/** What the locked camera found when it opened (P17.2). */
enum class LockedCameraStart {
    /** A vault with `inbox.pub`: captures can be sealed. */
    READY,

    /** No vault on this phone yet. */
    NO_VAULT,

    /** A vault, but no `inbox.pub` (one not opened since the app was updated): nothing can be sealed to it yet. */
    NOT_READY,

    /**
     * P24.5: a vault, but Pro has ended (read from the local `pro` file, no network): it asks for Pro and takes nothing.
     * Open the app leads to the unlock, then the Pro sheet. Billing never connects from a locked window (rule 3).
     */
    NEEDS_PRO,
}

/**
 * P24.5: what a locked window found, in this order: no vault (whatever Pro says, nothing can be sealed), Pro ended,
 * no `inbox.pub`, ready. Shared by the camera, the scanner and the recorder.
 */
fun lockedStart(vaultExists: Boolean, proEnded: Boolean, available: Boolean): LockedCameraStart = when {
    !vaultExists -> LockedCameraStart.NO_VAULT
    proEnded -> LockedCameraStart.NEEDS_PRO
    !available -> LockedCameraStart.NOT_READY
    else -> LockedCameraStart.READY
}

/** The locked camera's own words (P17.2, plan E2), kept here so the tests and the help agree. */
object LockedCameraText {
    /** E2: the line after each capture. */
    const val SAVED = "Saved. Unlock to see it in the vault."
    const val NO_VAULT = "Set up the vault first. Open the app to make one; then the camera works here."
    const val NOT_READY = "Set up the vault first: open the app and unlock it once; then the camera works here."

    /** P24.5: the shortcut opened without Pro (plan F3.4). */
    const val NEEDS_PRO = "Camera from your home screen is part of Pro."

    /**
     * P24.5: the way to the unlock and the Pro sheet. "the app", not its name: a disguise may be on, and this window
     * shows over the lock screen.
     */
    const val OPEN_APP = "Open the app"
    const val DENIED = "The camera is not allowed. Unlock your phone, then tap Try again to allow it."
    const val VIDEO_PAGE = "A video from this session. Unlock to watch it in the vault."
    const val VIEWER_NOTE = "Only what you took since opening the camera shows here."

    /** Review M5: `inbox.pub` went away mid-session; the camera stops. */
    const val CANT_SAVE = "Can't save right now. Unlock the vault once, then try again."

    /** P21.6: under the shutter the whole time, as the Camera board's locked variant says it. */
    const val BADGE = "Locked · unlock to see these in the vault"
}

/** Which of this session's previews the viewer shows, or null when it is closed (P17.2). Main thread. */
class LockedViewerState {
    /** The [LockedSession.Preview.serial] shown first, or null: the viewer is closed. */
    var openAt by mutableStateOf<Int?>(null)

    val isOpen: Boolean get() = openAt != null

    /** The camera's quick settings, which Back closes before it leaves (P22.9). */
    val panels = CameraPanels()

    /**
     * P23.3, the locked scanner: a way out (Back or Close) waiting for the answer to "Discard the pages?", or null.
     * Leaving the window (Home, the screen off) never asks: it ends the session and wipes the pages.
     */
    var discardAsked by mutableStateOf<(() -> Unit)?>(null)
}

/** One hold on a decoded preview (P17.2, review I2): [close] lets go of it, at most once, from any thread. */
interface PreviewLease {
    val image: ImageBitmap

    fun close()
}

/** What [CameraScreen] needs in its locked mode: the session's previews and how to draw them (P17.2). */
class LockedPreviews(
    val session: LockedSession,
    /**
     * A hold on the preview [key] (["full-<serial>"][FULL] or ["thumb-<serial>"][THUMB]), decoded from the JPEG to
     * fit a long edge, or null. Called off the main thread. The platform keeps only a few held at once.
     */
    val image: (key: String, jpeg: ByteArray, longEdge: Int) -> PreviewLease?,
    val onOpen: (serial: Int) -> Unit,
) {
    companion object {
        const val FULL = "full-"
        const val THUMB = "thumb-"
    }
}

/**
 * The locked camera (P17.2, "Camera while locked"): the vault's own camera, opened from the Capture tile or
 * shortcut **without unlocking**. Its captures go into the locked inbox.
 *
 * - **Nothing in the vault can be reached from here**: no gallery button, no phone-camera button, no settings
 *   written. The corner thumbnail and the small viewer show only this session's own captures ([LockedSession]).
 * - With no vault, or one not ready, it says "Set up the vault first" and takes nothing.
 * - Always dark, like the camera.
 */
@Composable
fun LockedCameraScreen(
    start: LockedCameraStart,
    /** Null when [start] is not READY: no camera is opened then. */
    model: CameraModel?,
    session: LockedSession,
    viewer: LockedViewerState,
    preview: @Composable (CameraModel, Modifier) -> Unit,
    image: (key: String, jpeg: ByteArray, longEdge: Int) -> PreviewLease?,
    onClose: () -> Unit,
    /** A save met no `inbox.pub` mid-session (review M5): the camera has stopped, and the screen says so. */
    cannotSave: Boolean = false,
    /**
     * P23.3, P23.9: the scan the camera's Scan mode adds pages to, sealed into the locked inbox. Its pages (Pages,
     * Edit, Save, Saved) lie over the camera, as in the vault's camera.
     */
    scan: com.cairnlabs.core.scan.ScanModel? = null,
    /** The scanner's ways out: Close on its pages, and Done on its Saved page. */
    onScanClose: () -> Unit = onClose,
    /** P24.5: Open the app, on [LockedCameraStart.NEEDS_PRO]: the unlock, then the Pro sheet. */
    onOpenApp: () -> Unit = onClose,
    /** P36.12: a disguised app shows no cat here; unless told otherwise, none. */
    disguised: Boolean = true,
) {
    if (start == LockedCameraStart.NEEDS_PRO) {
        NotReady(LockedCameraText.NEEDS_PRO, onClose, open = onOpenApp)
        return
    }
    if (start != LockedCameraStart.READY || model == null) {
        NotReady(if (start == LockedCameraStart.NO_VAULT) LockedCameraText.NO_VAULT else LockedCameraText.NOT_READY, onClose)
        return
    }
    if (cannotSave) {
        NotReady(LockedCameraText.CANT_SAVE, onClose)
        return
    }
    val locked = remember(session, image) { LockedPreviews(session, image) { serial -> viewer.openAt = serial } }
    Box(Modifier.fillMaxSize()) {
        CameraScreen(
            model = model,
            gallery = null,
            preview = preview,
            onClose = onClose,
            onOpenPhoto = {},
            onPhoneCamera = null,
            locked = locked,
            panels = viewer.panels,
            scan = scan,
            ears = !disguised,
        )
        val at = viewer.openAt
        if (at != null && session.previews.isNotEmpty()) {
            LockedViewer(locked, at, onClose = { viewer.openAt = null })
        }
        // P23.3: the scanner's pages over the camera; the camera stays open under them for "Add a page" and "Retake".
        if (scan != null && scan.reviewing) {
            Box(Modifier.fillMaxSize()) {
                // Nothing to open while locked: the Saved page has Share, Scan another and Done instead.
                ScanScreen(scan, onClose = onScanClose, onOpen = {}, onDone = onScanClose)
            }
        }
        val leaving = viewer.discardAsked
        if (leaving != null && scan != null) {
            DiscardScanSheet(
                pages = scan.pageCount,
                onDiscard = {
                    viewer.discardAsked = null
                    leaving()
                },
                onKeep = { viewer.discardAsked = null },
            )
        }
    }
}

/**
 * P21.6: no board shows it, so it is built from the B2 pieces: the camera in a tinted tile ([HeroIcon]), the words
 * and a tonal Close, on the camera's black. The ✕ stays at the top left, where the camera has it.
 */
@Composable
private fun NotReady(text: String, onClose: () -> Unit, open: (() -> Unit)? = null) {
    if (emberUi()) {
        EmberNotReady(text, onClose, open)
        return
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        VaultIconButton(
            onClick = onClose,
            colors = IconButtonDefaults.iconButtonColors(containerColor = Glass, contentColor = Color.White),
            modifier = Modifier.safeDrawingPadding().padding(8.dp),
        ) { Icon(VaultIcons.Close, contentDescription = "Close camera") }
        Column(
            Modifier.align(Alignment.Center).safeDrawingPadding().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            HeroIcon(VaultIcons.PhotoCamera)
            Spacer(Modifier.height(20.dp))
            Text(text, color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(28.dp))
            if (open != null) {
                PrimaryAction(LockedCameraText.OPEN_APP, open)
                Spacer(Modifier.height(8.dp))
            }
            TonalAction("Close", onClick = onClose)
        }
    }
}

/** The hold one place on screen has on a decoded preview; let go when it leaves, or at once if it left before the decode ended. */
private class Holding {
    @kotlin.concurrent.Volatile var lease: PreviewLease? = null
    @kotlin.concurrent.Volatile var left = false
}

/**
 * A preview's picture while this place shows it (review I2): decoded off the main thread, and let go of when the
 * place leaves the screen (a viewer page swiped away, the corner replaced), so the platform can erase it. Null
 * until it is ready, or if it will not decode.
 */
@Composable
private fun shown(locked: LockedPreviews, key: String, jpeg: ByteArray?, longEdge: Int): ImageBitmap? {
    val holding = remember(key, jpeg) { Holding() }
    DisposableEffect(holding) {
        onDispose {
            holding.left = true
            holding.lease?.close()
        }
    }
    val image by produceState<ImageBitmap?>(null, holding) {
        val bytes = jpeg ?: return@produceState
        value = withContext(Dispatchers.Default) {
            val lease = locked.image(key, bytes, longEdge)
            holding.lease = lease
            // Left the screen while decoding: let go now (a lease closes once, whoever gets there first).
            if (holding.left) lease?.close()
            lease?.image
        }
    }
    return image
}

/** The corner: the newest capture of this session, popping in as each lands; a tap opens the viewer. */
@Composable
internal fun LockedLastShot(locked: LockedPreviews) {
    val last = locked.session.latest
    if (last == null) {
        EmptyShot()
        return
    }
    androidx.compose.runtime.key(last.serial) {
        val image = shown(locked, "${LockedPreviews.THUMB}${last.serial}", last.thumbnail, THUMB_EDGE)
        val pop = remember { Animatable(0.6f) }
        // Ember (Android only): the new shot pops on the menu spring, in the camera's glass.
        val ember = emberUi()
        val spec: androidx.compose.animation.core.FiniteAnimationSpec<Float> = if (ember) EmberMotion.springMenu() else VaultMotion.snappy()
        LaunchedEffect(Unit) { pop.animateTo(1f, spec) }
        Box(
            Modifier
                .size(SideSize)
                .graphicsLayer {
                    scaleX = pop.value
                    scaleY = pop.value
                }
                .then(if (ember) Modifier.emberPress() else Modifier.pressScale())
                .clip(LastShotShape)
                .background(if (ember) EmberCameraGlass else Glass)
                .border(2.dp, Color.White.copy(alpha = 0.9f), LastShotShape)
                .clickable { locked.onOpen(last.serial) }
                .semantics { contentDescription = if (last.isVideo) "Last video" else "Last photo" },
            contentAlignment = Alignment.Center,
        ) {
            if (image != null) {
                Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(VaultIcons.PhotoCamera, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
            if (last.isVideo) Icon(VaultIcons.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
        }
    }
}

/** The small viewer (plan E2): this session's captures only, newest last; a video shows its still frame. */
@Composable
private fun LockedViewer(locked: LockedPreviews, openAt: Int, onClose: () -> Unit) {
    val session = locked.session
    val previews = session.previews
    val start = previews.indexOfFirst { it.serial == openAt }.let { if (it < 0) previews.lastIndex else it }
    val pager = rememberPagerState(initialPage = start) { session.previews.size }
    val ember = emberUi()
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), key = { session.previews.getOrNull(it)?.serial ?: -it }) { page ->
            val p = session.previews.getOrNull(page) ?: return@HorizontalPager
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val full = shown(locked, "${LockedPreviews.FULL}${p.serial}", p.full, FULL_EDGE)
                val thumb = if (p.full == null) shown(locked, "${LockedPreviews.THUMB}${p.serial}", p.thumbnail, THUMB_EDGE) else null
                val image = full ?: thumb
                if (image != null) {
                    Image(image, contentDescription = if (p.isVideo) "Video" else "Photo", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
                if (p.isVideo) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(VaultIcons.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(56.dp))
                        Spacer(Modifier.height(8.dp))
                        Text(LockedCameraText.VIDEO_PAGE, color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().safeDrawingPadding().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (ember) {
                EmberCameraButton("Back to the camera", onClose) { tint ->
                    Icon(VaultIcons.Close, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
                }
            } else {
                VaultIconButton(
                    onClick = onClose,
                    colors = IconButtonDefaults.iconButtonColors(containerColor = Glass, contentColor = Color.White),
                ) { Icon(VaultIcons.Close, contentDescription = "Back to the camera") }
            }
            // P21.6: the count in a pill of the camera's glass. Ember: a caption in a floating glass pill.
            Text(
                "${pager.currentPage + 1} of ${session.previews.size}",
                color = Color.White,
                style = if (ember) Ember.type.caption.tabular() else MaterialTheme.typography.labelLarge,
                modifier = Modifier
                    .background(if (ember) EmberCameraGlass else Glass, CircleShape)
                    .then(if (ember) Modifier.border(1.dp, Ember.colors.hairline, CircleShape) else Modifier)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            )
            Spacer(Modifier.size(48.dp))
        }
        Text(
            LockedCameraText.VIEWER_NOTE,
            color = Color.White.copy(alpha = 0.8f),
            textAlign = TextAlign.Center,
            style = if (ember) Ember.type.help else MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(16.dp),
        )
    }
}

/** A thumbnail is a 256-pixel square at most; the viewer's picture is decoded to about a phone screen's height. */
private const val THUMB_EDGE = 256
private const val FULL_EDGE = 2048

/**
 * Ember (Android only): the locked camera when it cannot take anything, on the camera's black: the close circle where
 * the camera has it, a coral camera circle, the words, then Open the app as the one inverse primary (when offered) and
 * Close as the outlined second, or Close alone as the primary.
 */
@Composable
private fun EmberNotReady(text: String, onClose: () -> Unit, open: (() -> Unit)?) {
    val c = Ember.colors
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        EmberCameraButton("Close camera", onClose, Modifier.safeDrawingPadding().padding(12.dp)) { tint ->
            Icon(VaultIcons.Close, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        }
        Column(
            // Clear of the close circle at the top, and it scrolls when large text needs more room.
            Modifier.align(Alignment.Center).safeDrawingPadding().padding(top = 64.dp, bottom = 16.dp).widthIn(max = 480.dp).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            EmberTintCircle(VaultIcons.PhotoCamera, c.tints.coral, size = 64.dp)
            Spacer(Modifier.height(16.dp))
            Text(text, color = c.textPrimary, textAlign = TextAlign.Center, style = Ember.type.body)
            Spacer(Modifier.height(32.dp))
            if (open != null) {
                EmberPrimaryPill(LockedCameraText.OPEN_APP, open, Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                EmberSecondaryPill("Close", onClose, Modifier.fillMaxWidth())
            } else {
                EmberPrimaryPill("Close", onClose, Modifier.fillMaxWidth())
            }
        }
    }
}
