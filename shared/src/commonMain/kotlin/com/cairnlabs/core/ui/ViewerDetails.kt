package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.backup.auto.BackedUpTo
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.gallery.CorrectionText
import com.cairnlabs.core.gallery.Corrections
import com.cairnlabs.core.gallery.InPhoto
import com.cairnlabs.core.smart.face.FaceRef
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Where a photo is kept, for its Details. Null, no line, while the open vault has no backup of its own that is on: a decoy never
 * has one, so there a line would be missing that every other vault has. [waiting]: not backed up yet. [away]: not on this phone.
 */
internal fun keptLine(where: BackedUpTo?, waiting: Boolean, away: Boolean): String? {
    val place = if ((where ?: return null) == BackedUpTo.DRIVE) "in the encrypted cloud" else "in the encrypted folder"
    return if (away) "Only $place" else if (waiting) "On this phone" else "On this phone and $place"
}

/** A file's name as the viewer's top shows it: without its last ending, if something is left before it. */
internal fun nameWithoutEnding(name: String): String {
    val dot = name.lastIndexOf('.')
    return if (dot > 0) name.substring(0, dot) else name
}

/** Details has a People part for a photo and for a video (added by hand: no face is ever read in a video). */
internal fun showsPeople(facesOn: Boolean, mediaType: Long): Boolean =
    facesOn && (mediaType == ItemV2.MEDIA_PHOTO || mediaType == ItemV2.MEDIA_VIDEO)

/** An open photo's or video's People and Categories, before the facts of its Details (new look; Owner 2026-12-27). */
@Composable
internal fun ViewerDetailsTop(
    item: ItemV2,
    corrections: Corrections,
    /** The gallery as it is arranged now: the categories are read again when it changes. */
    arranged: Any,
    crop: ((FaceRef, (ImageBitmap?) -> Unit) -> () -> Unit)?,
    onCloseDetails: () -> Unit,
) {
    if (!emberUi()) return
    if (showsPeople(corrections.facesOn, item.mediaType)) {
        var found by remember(item.id) { mutableStateOf<InPhoto?>(null) }
        var reading by remember(item.id) { mutableStateOf(true) }
        // Asked again after each correction; the last answer stays until the new one, and a late one is dropped.
        LaunchedEffect(item.id, corrections.changes) {
            found = suspendCancellableCoroutine { asked -> corrections.whoIsIn(item.id) { if (asked.isActive) asked.resume(it) } }
            reading = false
        }
        val inPhoto = found
        if (inPhoto != null) {
            PeoplePart(item, inPhoto, corrections, crop, onCloseDetails)
        } else if (reading) {
            // Its room is kept while it is read, so nothing under it moves once the faces are there.
            PartHeading(PeopleText.TITLE)
            Faces { Choice(" ", coral = false, onClick = null) { Box(Modifier.size(FACE).clip(CircleShape).background(Ember.colors.surface2)) } }
        }
    }
    if (corrections.photoSearchOn) CategoriesPart(item, corrections, arranged)
}

@Composable
private fun PeoplePart(
    item: ItemV2,
    inPhoto: InPhoto,
    corrections: Corrections,
    crop: ((FaceRef, (ImageBitmap?) -> Unit) -> () -> Unit)?,
    onCloseDetails: () -> Unit,
) {
    PartHeading(PeopleText.TITLE)
    Faces {
        for ((person, face) in inPhoto.people) {
            FaceChoice(person.name.orEmpty(), face?.face ?: person.picture, crop, onClick = { corrections.askSomeone(item, person, face, inPhoto.named) })
        }
        val unnamed = inPhoto.unnamed
        if (unnamed.isNotEmpty()) {
            FaceChoice(PeopleText.ADD_NAME, unnamed.first().face, crop, coral = true, onClick = {
                // Several are marked on the photo itself, so Details makes way first.
                if (unnamed.size > 1) onCloseDetails()
                corrections.askUnnamed(item, unnamed, inPhoto.named)
            })
        }
        // Someone with a name who is not in it yet, or a new name.
        AddCircle("Add", onClick = { corrections.askAddPerson(item, inPhoto.named.filter { item.id !in it.photos }) })
    }
}

@Composable
private fun CategoriesPart(item: ItemV2, corrections: Corrections, arranged: Any) {
    val names = remember(item.id, corrections.changes, arranged) { corrections.categoriesOf(item.id) }
    PartHeading(SmartText.CATEGORIES)
    Pills {
        for (name in names) {
            CategoryPill(name, cross = true, said = "Take out of $name", onClick = { corrections.takeOutOf(name, item) })
        }
        CategoryPill("Add", plus = true, said = CorrectionText.ADD_TO_CATEGORY, onClick = { corrections.askCategory(listOf(item), without = names) })
    }
}

/** A correction's notice with Undo, at the bottom of Details: the usual place is behind the sheet. */
@Composable
internal fun DetailsNotice(corrections: Corrections) {
    val said = corrections.notice ?: return
    UndoPill(
        said,
        said.text,
        detail = null,
        onUndo = if (said.undo != null) corrections::undo else null,
        onTimeout = { corrections.dismiss(said) },
        modifier = Modifier.padding(bottom = 12.dp),
    )
}

@Composable
internal fun PartHeading(text: String) =
    Text(text, style = Ember.type.rowTitle, color = Ember.colors.textSecondary, modifier = Modifier.padding(bottom = 8.dp).semantics { heading() })

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Faces(content: @Composable () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Pills(content: @Composable () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

/** [face]'s round picture, or the person mark where there is none. Let go of when it leaves the screen. */
@Composable
internal fun RoundFace(face: FaceRef?, crop: ((FaceRef, (ImageBitmap?) -> Unit) -> () -> Unit)?, size: Dp = FACE) {
    Box(Modifier.size(size).clip(CircleShape).background(Ember.colors.surface4), contentAlignment = Alignment.Center) {
        if (face != null && crop != null) FaceCircle(face, crop, size / 2) else PersonMark(size / 2)
    }
}

/** A face with a name under it, the whole of it one button. */
@Composable
internal fun FaceChoice(
    label: String,
    face: FaceRef?,
    crop: ((FaceRef, (ImageBitmap?) -> Unit) -> () -> Unit)?,
    onClick: () -> Unit,
    coral: Boolean = false,
) = Choice(label, coral, onClick) { RoundFace(face, crop) }

/** A dashed circle with a plus: someone who is not among the faces. */
@Composable
internal fun AddCircle(label: String, onClick: () -> Unit) = Choice(label, coral = true, onClick = onClick) {
    val line = Ember.colors.textSecondary
    val dashed = Modifier.drawBehind {
        val width = 1.dp.toPx()
        val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
        drawCircle(line, radius = (size.minDimension - width) / 2, style = Stroke(width, pathEffect = dash))
    }
    Box(Modifier.size(FACE).then(dashed), contentAlignment = Alignment.Center) {
        Icon(VaultIcons.Add, contentDescription = null, tint = Ember.colors.coralText, modifier = Modifier.size(32.dp))
    }
}

@Composable
private fun Choice(label: String, coral: Boolean, onClick: (() -> Unit)?, picture: @Composable () -> Unit) {
    Column(
        Modifier.width(80.dp)
            .then(if (onClick != null) Modifier.emberClickable(androidx.compose.foundation.shape.RoundedCornerShape(12.dp), onClick = onClick) else Modifier.clearAndSetSemantics { }),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        picture()
        Text(
            label,
            style = Ember.type.meta,
            color = if (coral) Ember.colors.coralText else Ember.colors.textPrimary,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A category as a pill, 48 dp high; with a [cross] the whole pill takes the photo out. [said] replaces its words. [picture]: a round one before them. */
@Composable
internal fun CategoryPill(name: String, onClick: () -> Unit, plus: Boolean = false, cross: Boolean = false, said: String? = null, picture: (@Composable () -> Unit)? = null) {
    val c = Ember.colors
    val color = if (plus) c.coralText else c.textPrimary
    Row(
        Modifier
            .emberClickable(CircleShape, onClick = onClick)
            .then(if (said != null) Modifier.semantics { contentDescription = said } else Modifier)
            .background(c.surface2, CircleShape)
            .heightIn(min = 48.dp)
            .padding(start = if (picture != null) 6.dp else 16.dp, end = 16.dp, top = if (picture != null) 6.dp else 8.dp, bottom = if (picture != null) 6.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (picture != null) Box(Modifier.size(36.dp)) { picture() }
        if (plus) Icon(VaultIcons.Add, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
        Text(
            name,
            style = Ember.type.body,
            color = color,
            maxLines = if (plus) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).then(if (said != null) Modifier.clearAndSetSemantics { } else Modifier),
        )
        if (cross) Icon(VaultIcons.Close, contentDescription = null, tint = c.textSecondary, modifier = Modifier.size(16.dp))
    }
}

private val FACE = 72.dp
