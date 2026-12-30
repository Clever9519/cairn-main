package com.cairnlabs.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.dp
import com.cairnlabs.core.format.v2.ItemV2
import com.cairnlabs.core.format.v2.SmartCategories
import com.cairnlabs.core.gallery.CorrectionText
import com.cairnlabs.core.gallery.Corrections
import com.cairnlabs.core.gallery.GalleryModel
import com.cairnlabs.core.smart.face.PersonShown
import com.cairnlabs.core.ui.ember.Ember
import com.cairnlabs.core.ui.ember.emberClickable
import com.cairnlabs.core.ui.ember.emberUi
import com.cairnlabs.core.ui.theme.VaultIcons

/**
 * "Album" in the new look's choosing bar (design 3.9): one sheet for the [chosen] photos, with the owner's albums, the people
 * and the categories, each with a way to make a new one. People and categories are there while Smart search has them on; while
 * it has neither, one row says where they are switched on.
 */
@Composable
internal fun EmberChosenAlbumSheet(
    chosen: List<ItemV2>,
    model: GalleryModel<ImageBitmap>,
    corrections: Corrections?,
    onNewAlbum: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!emberUi()) return
    if (chosen.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val offers = corrections?.offers(chosen, inViewer = false)
    val crop = LocalSmartFolders.current?.crop
    var typing by remember { mutableStateOf<Typing?>(null) }
    VaultSheet(onDismiss = onDismiss, title = CorrectionText.chosen(chosen.size, chosen.any { it.mediaType != ItemV2.MEDIA_PHOTO })) {
        PartHeading(moveLabel(inAlbum = !model.looseOnly, count = 1))
        Pills {
            for (tile in model.albums) {
                if (tile.album.id == model.openAlbumId) continue
                CategoryPill(tile.album.name, onClick = {
                    onDismiss()
                    model.addToAlbum(tile.album.id, chosen.map { it.id }) {}
                })
            }
            CategoryPill("New album", plus = true, onClick = onNewAlbum)
        }
        if (corrections != null && offers?.addToPerson == true) {
            var people by remember { mutableStateOf<List<PersonShown>?>(null) }
            LaunchedEffect(corrections) { corrections.whoToChoose { people = it.orEmpty() } }
            PartHeading(CorrectionText.ADD_TO_PERSON)
            Faces {
                for (p in people.orEmpty()) FaceChoice(p.name.orEmpty(), p.picture, crop, onClick = {
                    onDismiss()
                    corrections.addToPerson(p, chosen)
                })
                AddCircle(CorrectionText.NEW_NAME, onClick = { typing = Typing.PERSON })
            }
        }
        if (corrections != null && offers?.addToCategory == true) {
            val covers = model.categoryCovers
            PartHeading(CorrectionText.ADD_TO_CATEGORY)
            Pills {
                for (name in corrections.categories) {
                    CategoryPill(name, picture = {
                        Box(Modifier.fillMaxSize().clip(CircleShape).background(Ember.colors.surface4), contentAlignment = Alignment.Center) {
                            val cover = covers[name.trim().lowercase()]
                            val thumb = cover?.thumbId
                            if (cover != null && thumb != null) CoverImage(cover.id, thumb, model)
                            else Icon(VaultIcons.Image, contentDescription = null, tint = Ember.colors.textSecondary, modifier = Modifier.size(18.dp))
                        }
                    }, onClick = {
                        onDismiss()
                        corrections.addToCategory(name, chosen)
                    })
                }
                CategoryPill(CorrectionText.NEW_CATEGORY, plus = true, onClick = { typing = Typing.CATEGORY })
            }
        }
        SmartSearchOffer(corrections, onLeave = onDismiss)
    }
    when (typing) {
        Typing.PERSON -> PersonNameDialog(null, onDismiss = { typing = null }, title = CorrectionText.NEW_NAME, onSave = { name ->
            onDismiss()
            corrections?.addToNewPerson(name, chosen)
        })
        Typing.CATEGORY -> CategoryNameDialog(onDismiss = { typing = null }, onSave = { name ->
            onDismiss()
            corrections?.addToCategory(name, chosen)
        })
        null -> {}
    }
}

private enum class Typing { PERSON, CATEGORY }

/** "Add a category": its name. */
@Composable
internal fun CategoryNameDialog(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    val ok = name.isNotBlank()
    VaultDialog(
        title = CorrectionText.NEW_CATEGORY,
        onDismiss = onDismiss,
        confirm = DialogAction(SmartText.ADD, { if (ok) onSave(name.trim()) }, DialogStyle.FILLED, enabled = ok),
        dismiss = DialogAction("Cancel", onDismiss),
    ) {
        PersonNameField(name, { name = it.take(SmartCategories.MAX_NAME) }, onDone = { if (ok) onSave(name.trim()) }, help = CorrectionText.CATEGORY_HELP)
    }
}

/** While neither people nor categories are on, where they are switched on; nothing where there is no Smart search. */
@Composable
internal fun SmartSearchOffer(corrections: Corrections?, onLeave: () -> Unit) {
    if (!emberUi()) return
    val smart = LocalSmartSearch.current ?: return
    if (corrections == null || corrections.facesOn || corrections.photoSearchOn) return
    val c = Ember.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .emberClickable(RoundedCornerShape(16.dp)) {
                onLeave()
                smart.onOpen()
            }
            .background(c.surface1, RoundedCornerShape(16.dp))
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(VaultIcons.Person, contentDescription = null, tint = c.textSecondary)
        Column(Modifier.weight(1f)) {
            Text(CorrectionText.OFFER, style = Ember.type.rowTitle, color = c.textPrimary)
            Text(CorrectionText.OFFER_DETAIL, style = Ember.type.meta, color = c.textSecondary)
        }
        Icon(VaultIcons.ChevronRight, contentDescription = null, tint = c.textSecondary)
    }
}
