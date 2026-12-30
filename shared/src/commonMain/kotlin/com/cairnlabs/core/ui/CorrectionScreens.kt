package com.cairnlabs.core.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.CorrectionAsk
import com.cairnlabs.core.gallery.CorrectionText
import com.cairnlabs.core.gallery.HiddenText
import com.cairnlabs.core.gallery.Corrections
import com.cairnlabs.core.smart.face.FaceInPhoto
import com.cairnlabs.core.smart.face.HiddenQuestion
import com.cairnlabs.core.smart.face.FaceRef
import com.cairnlabs.core.smart.face.PersonShown
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.EmberCircleButton
import com.cairnlabs.core.ui.ember.EmberSheetHandle
import com.cairnlabs.core.ui.ember.EmberTokensFor
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import com.cairnlabs.core.ui.theme.largeText

/* The sheets and the marked faces of a correction (docs/SMART_CORRECTIONS_SPEC.md). */

/**
 * The sheet [corrections] is asking with, if any: which category, or who. While an open photo's Details are up, the
 * viewer draws it ([fromDetails]) with [crop] and [onSeePerson], and the area's own call draws nothing.
 */
@Composable
internal fun CorrectionSheets(
    corrections: Corrections,
    crop: ((FaceRef, (ImageBitmap?) -> Unit) -> () -> Unit)? = null,
    onSeePerson: (PersonShown) -> Unit = {},
    fromDetails: Boolean = false,
) {
    if (corrections.inDetails && !fromDetails) return
    corrections.hiddenAsk?.let { HiddenJoinDialog(it.question, corrections::agree, corrections::cancelHidden) }
    val asking = corrections.asking ?: return
    if (emberUi()) {
        EmberCorrectionSheet(asking, corrections, crop ?: LocalSmartFolders.current?.crop, onSeePerson)
        return
    }
    val title = when (asking) {
        is CorrectionAsk.Category -> CorrectionText.ADD_TO_CATEGORY
        is CorrectionAsk.Person -> CorrectionText.ADD_TO_PERSON
        is CorrectionAsk.Who -> CorrectionText.WHO
        is CorrectionAsk.Someone -> asking.person.name.orEmpty()
    }
    VaultSheet(onDismiss = corrections::dismissSheet, title = title) { CorrectionSheetBody(asking, corrections) }
}

/** Asks before someone hidden is joined or shown again; Cancel, Back and a tap beside it change nothing. */
@Composable
internal fun HiddenJoinDialog(question: HiddenQuestion, onYes: () -> Unit, onCancel: () -> Unit) = VaultDialog(
    title = HiddenText.title(question),
    onDismiss = onCancel,
    confirm = DialogAction(HiddenText.yes(question), onYes, DialogStyle.FILLED),
    dismiss = DialogAction(HiddenText.CANCEL, onCancel),
    text = HiddenText.text(question),
)

@Composable
internal fun CorrectionSheetBody(asking: CorrectionAsk, corrections: Corrections) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    @Composable
    fun note(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp))
    when (asking) {
        is CorrectionAsk.Category -> {
            if (asking.categories.isEmpty()) note(CorrectionText.NO_CATEGORIES)
            for (name in asking.categories) SheetRow(VaultIcons.PhotoLibrary, name, onClick = { corrections.addToCategory(name) })
        }
        is CorrectionAsk.Person -> {
            if (asking.people.isEmpty()) note(CorrectionText.NO_PEOPLE)
            for (p in asking.people) SheetRow(VaultIcons.Person, p.name.orEmpty(), onClick = { corrections.addToPerson(p) })
        }
        is CorrectionAsk.Someone -> {}
        is CorrectionAsk.Who -> {
            asking.face.name?.let { note(CorrectionText.now(it)) }
            for (name in asking.others) SheetRow(VaultIcons.Person, name, onClick = { corrections.name(name) })
            var typed by remember(asking) { mutableStateOf("") }
            Box(Modifier.padding(top = 8.dp)) { PersonNameField(typed, { typed = it }, onDone = { corrections.name(typed) }) }
            PrimaryAction(PeopleText.SAVE, { corrections.name(typed) }, Modifier.fillMaxWidth().padding(top = 8.dp), enabled = typed.isNotBlank())
        }
    }
}

/** The photo with its faces boxed and numbered, over the same faces as a list; a tap on either asks who it is. */
@Composable
internal fun FacePickScreen(item: ItemV2, image: ImageBitmap, faces: List<FaceInPhoto>, onPick: (FaceInPhoto) -> Unit, onClose: () -> Unit) =
    EmberTokensFor(emberUi()) { FacePickBody(item, image, faces, onPick, onClose) }

/** Where [face] is on screen, as the text view places a saved corner. */
internal fun faceOnScreen(face: FaceInPhoto, view: Size, imageWidth: Int, imageHeight: Int, scale: Float, offset: Offset): List<Offset> {
    val f = face.face
    val xs = intArrayOf(f.x, f.x + f.w, f.x + f.w, f.x)
    val ys = intArrayOf(f.y, f.y, f.y + f.h, f.y + f.h)
    return List(4) { textCornerOnScreen(xs[it], ys[it], view, imageWidth, imageHeight, scale, offset) }
}

@Composable
private fun FacePickBody(item: ItemV2, image: ImageBitmap, faces: List<FaceInPhoto>, onPick: (FaceInPhoto) -> Unit, onClose: () -> Unit) {
    val c = Ember.colors
    val scope = rememberCoroutineScope()
    val zoom = remember(item.id) { ZoomState(scope) }
    var view by remember { mutableStateOf(Size.Zero) }
    val numbers = rememberTextMeasurer()
    val label = Ember.type.label.copy(color = Color.White)
    fun quads() = faces.map { faceOnScreen(it, view, image.width, image.height, zoom.scale, zoom.offset) }
    val slop = with(LocalDensity.current) { 16.dp.toPx() }
    val tap by rememberUpdatedState<(Offset) -> Unit> { at -> lineAt(at, quads(), slop)?.let { onPick(faces[it]) } }

    BoxWithConstraints(Modifier.fillMaxSize().background(c.bg)) {
        val sheetMost = maxHeight * if (largeText()) 0.6f else 0.48f
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().statusBarsPadding()) {
                Box(Modifier.fillMaxSize().padding(top = 64.dp).clipToBounds()) {
                    ZoomableImage(image, item, current = true, seen = true, onTap = {}, onZoomed = {}, shared = zoom, onTapAt = { tap(it) }, onSize = { view = it })
                    Canvas(Modifier.fillMaxSize()) {
                        for ((i, q) in quads().withIndex()) {
                            val corner = CornerRadius(8.dp.toPx())
                            val box = Size(q[2].x - q[0].x, q[2].y - q[0].y)
                            drawRoundRect(Color.Black.copy(alpha = 0.6f), q[0], box, corner, style = Stroke(5.dp.toPx()))
                            drawRoundRect(c.coral, q[0], box, corner, style = Stroke(3.dp.toPx()))
                            val number = numbers.measure("${i + 1}", label)
                            val pad = 6.dp.toPx()
                            val tag = Size(number.size.width + pad * 2, number.size.height.toFloat())
                            drawRoundRect(Color.Black.copy(alpha = 0.7f), q[0], tag, corner)
                            drawText(number, topLeft = q[0] + Offset(pad, 0f))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    EmberCircleButton(VaultIcons.ArrowBack, "Back", onClose, fill = Color.Black.copy(alpha = 0.45f), tint = Color.White)
                    Spacer(Modifier.weight(1f))
                }
            }
            Column(
                Modifier.fillMaxWidth()
                    .heightIn(max = sheetMost)
                    .background(c.bgSheet, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .padding(horizontal = 12.dp),
            ) {
                Box(Modifier.fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) { EmberSheetHandle() }
                Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
                    Text(CorrectionText.WHO, style = Ember.type.screenTitle, color = c.textPrimary, modifier = Modifier.padding(start = 14.dp).semantics { heading() })
                    Text(CorrectionText.TAP_FACE, style = Ember.type.help, color = c.textSecondary, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
                    for ((i, face) in faces.withIndex()) {
                        Column(
                            Modifier.fillMaxWidth()
                                .emberClickable(RoundedCornerShape(12.dp)) { onPick(face) }
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(CorrectionText.face(i + 1, faces.size), style = Ember.type.body, color = c.textPrimary)
                            Text(face.name ?: CorrectionText.NOT_NAMED, style = Ember.type.meta, color = c.textSecondary)
                        }
                    }
                }
            }
        }
    }
}

/** The new look's sheets: faces and names, and pills for the categories. */
@Composable
private fun EmberCorrectionSheet(
    asking: CorrectionAsk,
    corrections: Corrections,
    crop: ((FaceRef, (ImageBitmap?) -> Unit) -> () -> Unit)?,
    onSeePerson: (PersonShown) -> Unit,
) {
    val c = Ember.colors
    val title = when (asking) {
        is CorrectionAsk.Category -> CorrectionText.ADD_TO_CATEGORY
        is CorrectionAsk.Person -> when {
            !corrections.inDetails -> CorrectionText.ADD_TO_PERSON
            asking.photos.any { it.mediaType == ItemV2.MEDIA_VIDEO } -> CorrectionText.ADD_PERSON_VIDEO
            else -> CorrectionText.ADD_PERSON
        }
        // These have a face beside the title.
        is CorrectionAsk.Who, is CorrectionAsk.Someone -> null
    }
    var typingNew by remember(asking) { mutableStateOf(false) }
    VaultSheet(onDismiss = corrections::dismissSheet, title = title) {
        when (asking) {
            is CorrectionAsk.Category -> {
                Pills {
                    for (name in asking.categories) CategoryPill(name, onClick = { corrections.addToCategory(name) })
                    CategoryPill(CorrectionText.NEW_CATEGORY, plus = true, onClick = { typingNew = true })
                }
                if (typingNew) CategoryNameDialog(onSave = corrections::addToCategory, onDismiss = { typingNew = false })
            }
            is CorrectionAsk.Person -> {
                Faces {
                    for (p in asking.people) FaceChoice(p.name.orEmpty(), p.picture, crop, onClick = { corrections.addToPerson(p) })
                    AddCircle(CorrectionText.NEW_NAME, onClick = { typingNew = true })
                }
                if (typingNew) PersonNameDialog(null, onSave = corrections::addToNewPerson, onDismiss = { typingNew = false }, title = CorrectionText.NEW_NAME)
            }
            is CorrectionAsk.Someone -> {
                val name = asking.person.name.orEmpty()
                val count = asking.person.photos.size
                FaceTitle(name, if (count == 1) "1 item" else "$count items", asking.face?.face ?: asking.person.picture, crop)
                ChevronRow(VaultIcons.Image, CorrectionText.SEE_PHOTOS) {
                    corrections.dismissSheet()
                    onSeePerson(asking.person)
                }
                ChevronRow(VaultIcons.Person, CorrectionText.isnt(name), corrections::notSomeone)
            }
            is CorrectionAsk.Who -> {
                var typing by remember(asking) { mutableStateOf(false) }
                FaceTitle(CorrectionText.WHO, null, asking.face.face, crop)
                val others = asking.others
                Faces {
                    for (p in asking.people.filter { it.name.orEmpty() in others }) {
                        FaceChoice(p.name.orEmpty(), p.picture, crop, onClick = { corrections.name(p.name.orEmpty()) })
                    }
                    AddCircle(CorrectionText.NEW_NAME, onClick = { typing = true })
                }
                if (asking.notSure != null) {
                    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                        QuietAction(CorrectionText.NOT_SURE, corrections::notSure)
                    }
                }
                if (typing) {
                    PersonNameDialog(
                        null,
                        onSave = { typed -> typing = false; corrections.name(typed) },
                        onDismiss = { typing = false },
                        title = CorrectionText.NEW_NAME,
                    )
                }
            }
        }
    }
}

/** A face (64 dp) beside the sheet's title. */
@Composable
private fun FaceTitle(title: String, detail: String?, face: FaceRef?, crop: ((FaceRef, (ImageBitmap?) -> Unit) -> () -> Unit)?) {
    val c = Ember.colors
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        RoundFace(face, crop, 64.dp)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = c.textPrimary, modifier = Modifier.semantics { heading() })
            if (detail != null) Text(detail, style = Ember.type.meta, color = c.textSecondary)
        }
    }
}

@Composable
private fun ChevronRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    val c = Ember.colors
    Row(
        Modifier.fillMaxWidth().emberClickable(RoundedCornerShape(12.dp), onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = c.textSecondary)
        Text(label, style = Ember.type.body, color = c.textPrimary, modifier = Modifier.weight(1f))
        Icon(VaultIcons.ChevronRight, contentDescription = null, tint = c.textSecondary)
    }
}
